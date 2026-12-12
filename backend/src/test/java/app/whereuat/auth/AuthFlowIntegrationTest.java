package app.whereuat.auth;

import app.whereuat.email.EmailSender;
import app.whereuat.email.RenderedEmail;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end auth flows against a real Redis, including the outbox and mailer worker.
 * Each test uses its own client IP so per-IP rate limits don't leak between tests.
 */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "whereuat.auth.code-secret=test-secret",
        "whereuat.auth.jwt.allow-ephemeral-key=true",
        "whereuat.auth.rate-limits.login-per-minute=3",
        // No built-in sender: the capturing sender below is the only one.
        "whereuat.email.mode=test",
        "whereuat.email.max-per-minute=60000",
        "whereuat.email.poll-interval=20ms"
})
class AuthFlowIntegrationTest {
    private static final Pattern CODE = Pattern.compile("\\b(\\d{6})\\b");
    private static final String PASSWORD = "correct-horse-battery";
    private static final AtomicInteger NEXT_IP = new AtomicInteger(1);

    @Container
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8").withExposedPorts(6379);

    @TestConfiguration
    static class CapturingEmailConfig {
        @Bean
        CapturingEmailSender capturingEmailSender() {
            return new CapturingEmailSender();
        }
    }

    /** Codes per recipient; tests block on the queue instead of polling. */
    static class CapturingEmailSender implements EmailSender {
        private final Map<String, BlockingQueue<String>> codes = new ConcurrentHashMap<>();

        @Override
        public void send(RenderedEmail email) {
            var matcher = CODE.matcher(email.text());
            assertThat(matcher.find()).as("email contains a 6-digit code").isTrue();
            queue(email.to()).add(matcher.group(1));
        }

        String awaitCode(String to) throws InterruptedException {
            var code = queue(to).poll(10, TimeUnit.SECONDS);
            assertThat(code).as("code emailed to " + to).isNotNull();
            return code;
        }

        private BlockingQueue<String> queue(String to) {
            return codes.computeIfAbsent(to, ignored -> new LinkedBlockingQueue<>());
        }
    }

    private record TestUser(String username, String email, String ip) {
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    CapturingEmailSender emails;

    @Autowired
    StringRedisTemplate redis;

    @Test
    void signUpVerifyAndUseRotatingRefreshTokens() throws Exception {
        var user = newUser();
        register(user, PASSWORD).andExpect(status().isAccepted());

        var verified = verify(user, emails.awaitCode(user.email())).andExpect(status().isOk());
        mvc.perform(get("/me").header("Authorization", "Bearer " + read(verified, "$.data.accessToken")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value(user.username()));

        // Logout revokes the session it belongs to.
        var verifySession = read(verified, "$.data.refreshToken");
        postJson(user, "/auth/logout", "{\"refreshToken\":\"%s\"}".formatted(verifySession)).andExpect(status().isOk());
        refresh(user, verifySession).andExpect(status().isUnauthorized());

        // A second, independent session: rotation works, and reusing a rotated token revokes the family.
        var first = read(login(user, user.email(), PASSWORD).andExpect(status().isOk()), "$.data.refreshToken");
        var second = read(refresh(user, first).andExpect(status().isOk()), "$.data.refreshToken");
        refresh(user, first).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("REFRESH_TOKEN_REUSED"));
        refresh(user, second).andExpect(status().isUnauthorized());
    }

    @Test
    void pendingAccountExpiresUntilVerifiedAndCodeIsNotStoredInPlaintext() throws Exception {
        var user = newUser();
        register(user, PASSWORD).andExpect(status().isAccepted());
        var code = emails.awaitCode(user.email());
        var userId = redis.opsForValue().get("username:" + user.username());

        var pendingKeys = new String[]{"user:" + userId, "username:" + user.username(), "email:" + user.email()};
        for (var key : pendingKeys) {
            assertThat(redis.getExpire(key)).as("TTL of " + key).isPositive();
        }
        assertThat(redis.opsForHash().values("verify:" + userId)).doesNotContain(code);

        verify(user, code).andExpect(status().isOk());
        for (var key : pendingKeys) {
            assertThat(redis.getExpire(key)).as("TTL of " + key).isEqualTo(-1L);
        }
    }

    @Test
    void registeringAgainWithAPendingEmailDoesNotCreateADuplicate() throws Exception {
        var user = newUser();
        register(user, PASSWORD).andExpect(status().isAccepted());
        var code = emails.awaitCode(user.email());

        // Same email, different username: accepted (the code is re-sent once the cooldown allows it).
        var again = new TestUser("other_" + suffix(), user.email(), user.ip());
        register(again, PASSWORD).andExpect(status().isAccepted());
        assertThat(redis.hasKey("username:" + again.username())).isFalse();

        verify(user, code).andExpect(status().isOk());
        login(user, user.username(), PASSWORD).andExpect(status().isOk());
    }

    @Test
    void loginFailsUntilVerifiedWithoutRevealingWhichAccountsExist() throws Exception {
        var user = newUser();
        register(user, PASSWORD).andExpect(status().isAccepted());

        login(user, user.email(), PASSWORD).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("EMAIL_NOT_VERIFIED"));
        login(user, user.email(), "wrong-password-123").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("INVALID_CREDENTIALS"));
        login(user, "nobody_" + suffix(), PASSWORD).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("INVALID_CREDENTIALS"));
    }

    @Test
    void emailOnlyEndpointsRespondIdenticallyForKnownAndUnknownEmails() throws Exception {
        var user = newUser();
        register(user, PASSWORD).andExpect(status().isAccepted());
        var unknown = "unknown_" + suffix() + "@example.com";

        for (var path : new String[]{"/auth/resend-verification", "/auth/forgot-password"}) {
            var known = postJson(user, path, "{\"email\":\"%s\"}".formatted(user.email()))
                    .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
            postJson(user, path, "{\"email\":\"%s\"}".formatted(unknown))
                    .andExpect(status().isAccepted()).andExpect(content().string(known));
        }
    }

    @Test
    void repeatedFailedLoginsAreRateLimited() throws Exception {
        var user = newUser();
        for (int attempt = 0; attempt < 3; attempt++) {
            login(user, user.username(), "wrong-password-123").andExpect(status().isUnauthorized());
        }
        login(user, user.username(), "wrong-password-123").andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error").value("RATE_LIMITED"));
    }

    @Test
    void verificationCodeIsBurnedAfterTooManyWrongAttempts() throws Exception {
        var user = newUser();
        register(user, PASSWORD).andExpect(status().isAccepted());
        var code = emails.awaitCode(user.email());
        var wrong = code.equals("000000") ? "111111" : "000000";

        for (int attempt = 1; attempt < 5; attempt++) {
            verify(user, wrong).andExpect(jsonPath("$.error").value("INVALID_CODE"));
        }
        verify(user, wrong).andExpect(jsonPath("$.error").value("CODE_ATTEMPTS_EXCEEDED"));
        verify(user, code).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("INVALID_CODE"));
    }

    @Test
    void passwordResetChangesThePasswordAndRevokesExistingSessions() throws Exception {
        var user = newUser();
        register(user, PASSWORD).andExpect(status().isAccepted());
        var session = read(verify(user, emails.awaitCode(user.email())).andExpect(status().isOk()), "$.data.refreshToken");

        postJson(user, "/auth/forgot-password", "{\"email\":\"%s\"}".formatted(user.email()))
                .andExpect(status().isAccepted());
        var newPassword = "new-correct-horse-42";
        postJson(user, "/auth/reset-password", "{\"email\":\"%s\",\"code\":\"%s\",\"newPassword\":\"%s\"}"
                .formatted(user.email(), emails.awaitCode(user.email()), newPassword))
                .andExpect(status().isOk());

        refresh(user, session).andExpect(status().isUnauthorized());
        login(user, user.username(), PASSWORD).andExpect(status().isUnauthorized());
        login(user, user.username(), newPassword).andExpect(status().isOk());
    }

    @Test
    void usernamesAreUniqueIgnoringCase() throws Exception {
        var user = newUser();
        register(user, PASSWORD).andExpect(status().isAccepted());

        register(new TestUser(user.username().toUpperCase(), "other_" + user.email(), user.ip()), PASSWORD)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("USERNAME_TAKEN"));
    }

    @Test
    void commonPasswordsAreRejected() throws Exception {
        register(newUser(), "password123").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("WEAK_PASSWORD"));
    }

    @Test
    void jwksPublishesOnlyThePublicKeyAndProtectedEndpointsRequireAToken() throws Exception {
        mvc.perform(get("/.well-known/jwks.json")).andExpect(status().isOk())
                .andExpect(jsonPath("$.keys[0].alg").value("ES256"))
                .andExpect(jsonPath("$.keys[0].d").doesNotExist());
        mvc.perform(get("/me")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
    }

    private static TestUser newUser() {
        var suffix = suffix();
        var ip = NEXT_IP.getAndIncrement();
        return new TestUser("user_" + suffix, "user_" + suffix + "@example.com", "10.0." + (ip / 256) + "." + (ip % 256));
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private ResultActions register(TestUser user, String password) throws Exception {
        return postJson(user, "/auth/register", "{\"username\":\"%s\",\"email\":\"%s\",\"password\":\"%s\"}"
                .formatted(user.username(), user.email(), password));
    }

    private ResultActions verify(TestUser user, String code) throws Exception {
        return postJson(user, "/auth/verify-email", "{\"email\":\"%s\",\"code\":\"%s\"}".formatted(user.email(), code));
    }

    private ResultActions login(TestUser user, String identifier, String password) throws Exception {
        return postJson(user, "/auth/login", "{\"identifier\":\"%s\",\"password\":\"%s\"}".formatted(identifier, password));
    }

    private ResultActions refresh(TestUser user, String refreshToken) throws Exception {
        return postJson(user, "/auth/refresh", "{\"refreshToken\":\"%s\"}".formatted(refreshToken));
    }

    private ResultActions postJson(TestUser user, String path, String body) throws Exception {
        return mvc.perform(post(path)
                .with(request -> {
                    request.setRemoteAddr(user.ip());
                    return request;
                })
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private static String read(ResultActions result, String path) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), path);
    }
}
