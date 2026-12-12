package app.whereuat.auth;

import app.whereuat.email.EmailOutbox;
import app.whereuat.email.EmailSender;
import app.whereuat.email.RenderedEmail;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.context.annotation.Bean;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end auth flows against a real Redis, including the outbox and mailer worker.
 */
@Testcontainers
@AutoConfigureMockMvc
@RecordApplicationEvents
@SpringBootTest(properties = {
        "whereuat.auth.code-secret=test-secret",
        "whereuat.auth.jwt.allow-ephemeral-key=true",
        "whereuat.auth.rate-limits.login-per-minute=3",
        // No built-in sender: the capturing sender below is the only one.
        "whereuat.email.mode=test",
        "whereuat.email.max-per-minute=60000",
        "whereuat.email.poll-interval=20ms",
        // Abandoned outbox entries are claimed after 2 x lock-ttl.
        "whereuat.email.lock-ttl=1s"
})
class AuthFlowIntegrationTest {
    private static final Pattern CODE = Pattern.compile("\\b(\\d{6})\\b");
    private static final RedisScript<Object> ENQUEUE_AND_READ_AS_CRASHED_REPLICA = RedisScript.of("""
            redis.call('XADD', KEYS[1], '*', unpack(ARGV))
            redis.call('XREADGROUP', 'GROUP', 'mailer', 'crashed-replica', 'COUNT', '1', 'STREAMS', KEYS[1], '>')
            """);
    private static final String PASSWORD = "correct-horse-battery";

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

        int pending(String to) {
            return queue(to).size();
        }

        private BlockingQueue<String> queue(String to) {
            return codes.computeIfAbsent(to, ignored -> new LinkedBlockingQueue<>());
        }
    }

    private record TestUser(String username, String email) {
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationEvents events;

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
        postJson("/auth/logout", "{\"refreshToken\":\"%s\"}".formatted(verifySession)).andExpect(status().isOk());
        refresh(verifySession).andExpect(status().isUnauthorized());
        assertThat(events.stream(SessionsRevokedEvent.class)).as("logout closes the user's sockets").hasSize(1);

        // A second, independent session: rotation works, and reusing a rotated token revokes the family.
        var first = read(login(user.email(), PASSWORD).andExpect(status().isOk()), "$.data.refreshToken");
        var second = read(refresh(first).andExpect(status().isOk()), "$.data.refreshToken");
        refresh(first).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("REFRESH_TOKEN_REUSED"));
        refresh(second).andExpect(status().isUnauthorized());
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
    void registeringAgainWithAPendingEmailIsRejected() throws Exception {
        var user = newUser();
        register(user, PASSWORD).andExpect(status().isAccepted());
        var code = emails.awaitCode(user.email());

        var again = new TestUser("other_" + suffix(), user.email());
        register(again, "another-password-99").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("EMAIL_TAKEN"));
        assertThat(redis.hasKey("username:" + again.username())).isFalse();

        // The original account is untouched: its code and password still work.
        verify(user, code).andExpect(status().isOk());
        login(user.username(), PASSWORD).andExpect(status().isOk());
    }

    @Test
    void loginFailsUntilVerifiedWithoutRevealingWhichAccountsExist() throws Exception {
        var user = newUser();
        register(user, PASSWORD).andExpect(status().isAccepted());

        login(user.email(), PASSWORD).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("EMAIL_NOT_VERIFIED"));
        login(user.email(), "wrong-password-123").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("INVALID_CREDENTIALS"));
        login("nobody_" + suffix(), PASSWORD).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("INVALID_CREDENTIALS"));
    }

    @Test
    void emailOnlyEndpointsRespondIdenticallyForKnownAndUnknownEmails() throws Exception {
        var user = newUser();
        register(user, PASSWORD).andExpect(status().isAccepted());
        var unknown = "unknown_" + suffix() + "@example.com";

        for (var path : new String[]{"/auth/resend-verification", "/auth/forgot-password"}) {
            var known = postJson(path, "{\"email\":\"%s\"}".formatted(user.email()))
                    .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
            postJson(path, "{\"email\":\"%s\"}".formatted(unknown))
                    .andExpect(status().isAccepted()).andExpect(content().string(known));
        }
    }

    @Test
    void repeatedFailedLoginsAreRateLimited() throws Exception {
        var user = newUser();
        for (int attempt = 0; attempt < 3; attempt++) {
            login(user.username(), "wrong-password-123").andExpect(status().isUnauthorized());
        }
        login(user.username(), "wrong-password-123").andExpect(status().isTooManyRequests())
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

        postJson("/auth/forgot-password", "{\"email\":\"%s\"}".formatted(user.email()))
                .andExpect(status().isAccepted());
        var newPassword = "new-correct-horse-42";
        postJson("/auth/reset-password", "{\"email\":\"%s\",\"code\":\"%s\",\"newPassword\":\"%s\"}"
                .formatted(user.email(), emails.awaitCode(user.email()), newPassword))
                .andExpect(status().isOk());

        assertThat(events.stream(SessionsRevokedEvent.class)).as("reset closes the user's sockets").hasSize(1);
        refresh(session).andExpect(status().isUnauthorized());
        login(user.username(), PASSWORD).andExpect(status().isUnauthorized());
        login(user.username(), newPassword).andExpect(status().isOk());
    }

    @Test
    void usernamesAreUniqueIgnoringCase() throws Exception {
        var user = newUser();
        register(user, PASSWORD).andExpect(status().isAccepted());

        register(new TestUser(user.username().toUpperCase(), "other_" + user.email()), PASSWORD)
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

    // --- Concurrency ------------------------------------------------------------------------------------------

    @Test
    void parallelWrongGuessesCannotExceedTheAttemptLimit() throws Exception {
        var user = newUser();
        register(user, PASSWORD).andExpect(status().isAccepted());
        var code = emails.awaitCode(user.email());
        var wrong = code.equals("000000") ? "111111" : "000000";

        var errors = inParallel(20, () -> errorOf(verify(user, wrong)));

        // Exactly one request sees the 5th failure and burns the code; the rest are either counted or find no code.
        assertThat(errors).containsOnly("INVALID_CODE", "CODE_ATTEMPTS_EXCEEDED");
        assertThat(errors).filteredOn("CODE_ATTEMPTS_EXCEEDED"::equals).hasSize(1);
        verify(user, code).andExpect(jsonPath("$.error").value("INVALID_CODE"));
    }

    @Test
    void aCodeCanBeUsedOnlyOnceUnderConcurrentRequests() throws Exception {
        var user = verifiedUser();
        postJson("/auth/forgot-password", "{\"email\":\"%s\"}".formatted(user.email())).andExpect(status().isAccepted());
        var code = emails.awaitCode(user.email());

        var statuses = inParallel(10, () -> postJson("/auth/reset-password",
                "{\"email\":\"%s\",\"code\":\"%s\",\"newPassword\":\"%s\"}"
                        .formatted(user.email(), code, "new-password-" + suffix()))
                .andReturn().getResponse().getStatus());

        assertThat(statuses).filteredOn(httpStatus -> httpStatus == 200).hasSize(1);
    }

    @Test
    void concurrentResendRequestsSendASingleCode() throws Exception {
        var user = verifiedUser();

        inParallel(10, () -> postJson("/auth/forgot-password", "{\"email\":\"%s\"}".formatted(user.email()))
                .andReturn().getResponse().getStatus());

        emails.awaitCode(user.email());
        awaitOutboxDrained();
        assertThat(emails.pending(user.email())).isZero();
    }

    @Test
    void anEmailAbandonedByACrashedReplicaIsSentExactlyOnce() throws Exception {
        var to = "abandoned_" + suffix() + "@example.com";
        // Add and read the entry atomically as another consumer, so the running worker can't pick it up first.
        redis.execute(ENQUEUE_AND_READ_AS_CRASHED_REPLICA, List.of(EmailOutbox.STREAM),
                "type", "VERIFY_EMAIL", "to", to, "username", "abandoned", "code", "424242", "locale", "en");
        var crashed = Consumer.from(EmailOutbox.GROUP, "crashed-replica");
        assertThat(redis.opsForStream().pending(EmailOutbox.STREAM, crashed, Range.unbounded(), 10)).hasSize(1);

        assertThat(emails.awaitCode(to)).isEqualTo("424242");
        awaitOutboxDrained();
        assertThat(emails.pending(to)).isZero();
    }

    @Test
    void anUnreadableOutboxEntryIsDeadLetteredWithoutBlockingTheQueue() throws Exception {
        redis.opsForStream().add(StreamRecords.newRecord().in(EmailOutbox.STREAM)
                .ofMap(Map.of("type", "NOT_A_TYPE", "to", "broken@example.com", "code", "999999")));
        var user = newUser();
        register(user, PASSWORD).andExpect(status().isAccepted());

        emails.awaitCode(user.email());
        var deadLetters = redis.opsForStream().range(EmailOutbox.DEAD_LETTER_STREAM, Range.unbounded());
        assertThat(deadLetters).anySatisfy(entry -> {
            assertThat(entry.getValue()).containsEntry("to", "broken@example.com");
            assertThat(entry.getValue()).doesNotContainKey("code");
        });
    }

    private static TestUser newUser() {
        var suffix = suffix();
        return new TestUser("user_" + suffix, "user_" + suffix + "@example.com");
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private ResultActions register(TestUser user, String password) throws Exception {
        return postJson("/auth/register", "{\"username\":\"%s\",\"email\":\"%s\",\"password\":\"%s\"}"
                .formatted(user.username(), user.email(), password));
    }

    private ResultActions verify(TestUser user, String code) throws Exception {
        return postJson("/auth/verify-email", "{\"email\":\"%s\",\"code\":\"%s\"}".formatted(user.email(), code));
    }

    private ResultActions login(String identifier, String password) throws Exception {
        return postJson("/auth/login", "{\"identifier\":\"%s\",\"password\":\"%s\"}".formatted(identifier, password));
    }

    private ResultActions refresh(String refreshToken) throws Exception {
        return postJson("/auth/refresh", "{\"refreshToken\":\"%s\"}".formatted(refreshToken));
    }

    private ResultActions postJson(String path, String body) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private TestUser verifiedUser() throws Exception {
        var user = newUser();
        register(user, PASSWORD).andExpect(status().isAccepted());
        verify(user, emails.awaitCode(user.email())).andExpect(status().isOk());
        return user;
    }

    private static String errorOf(ResultActions result) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.error");
    }

    /** Runs {@code count} copies of the task at the same time and returns their results. */
    private static <T> List<T> inParallel(int count, Callable<T> task) throws Exception {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = IntStream.range(0, count).mapToObj(i -> executor.submit(() -> {
                start.await();
                return task.call();
            })).toList();
            start.countDown();
            var results = new ArrayList<T>(count);
            for (var future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    /** The mailer deletes an entry only after sending it, so an empty stream means everything was handled. */
    private void awaitOutboxDrained() throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (redis.opsForStream().size(EmailOutbox.STREAM) > 0) {
            assertThat(System.nanoTime()).as("outbox drained in time").isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    private static String read(ResultActions result, String path) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), path);
    }
}
