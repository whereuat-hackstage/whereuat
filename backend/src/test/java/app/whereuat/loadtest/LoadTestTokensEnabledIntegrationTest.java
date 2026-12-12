package app.whereuat.loadtest;

import app.whereuat.user.User;
import app.whereuat.user.UserStatus;
import app.whereuat.user.UserStore;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "whereuat.auth.code-secret=test-secret",
        "whereuat.auth.jwt.allow-ephemeral-key=true",
        "whereuat.email.mode=log",
        "whereuat.loadtest.enabled=true",
        "whereuat.loadtest.secret=" + LoadTestTokensEnabledIntegrationTest.SECRET,
        "whereuat.loadtest.token-ttl=2h"
})
class LoadTestTokensEnabledIntegrationTest {
    static final String SECRET = "a-test-secret-that-is-long-enough-123";

    @Container
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8").withExposedPorts(6379);

    @Autowired
    MockMvc mvc;

    @Autowired
    UserStore userStore;

    @Test
    void mintsLongLivedTokensForSyntheticUsers() throws Exception {
        var first = seedUser(LoadTestTokenService.SYNTHETIC_ID_PREFIX, true);
        var second = seedUser(LoadTestTokenService.SYNTHETIC_ID_PREFIX, true);

        var result = mint(SECRET, first, second, first).andExpect(status().isOk());
        String token = read(result, "$.data.accessTokens['" + first + "']");
        assertThat((Object) read(result, "$.data.accessTokens['" + second + "']")).isNotNull();
        assertThat(lifetime(token)).isEqualTo(Duration.ofHours(2));

        mvc.perform(get("/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(first));
    }

    @Test
    void refusesARealUserAndTheWholeBatchWithIt() throws Exception {
        var synthetic = seedUser(LoadTestTokenService.SYNTHETIC_ID_PREFIX, true);
        var real = seedUser("", false);

        mint(SECRET, synthetic, real).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("NOT_SYNTHETIC_USER"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void refusesUsersThatFailAnyOfTheSyntheticChecks() throws Exception {
        // synth- id without the flag, flag without the synth- id, a pending user, an unknown user
        mint(SECRET, seedUser(LoadTestTokenService.SYNTHETIC_ID_PREFIX, false, true)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("NOT_SYNTHETIC_USER"));
        mint(SECRET, seedUser("", true, true)).andExpect(status().isForbidden());
        mint(SECRET, seedUser(LoadTestTokenService.SYNTHETIC_ID_PREFIX, true, false)).andExpect(status().isForbidden());
        mint(SECRET, LoadTestTokenService.SYNTHETIC_ID_PREFIX + "missing").andExpect(status().isForbidden());
    }

    @Test
    void requiresTheSharedSecret() throws Exception {
        var synthetic = seedUser(LoadTestTokenService.SYNTHETIC_ID_PREFIX, true);

        mint(null, synthetic).andExpect(status().isUnauthorized());
        mint(SECRET + "x", synthetic).andExpect(status().isUnauthorized());
    }

    @Test
    void checksTheSecretBeforeTheBody() throws Exception {
        mint(SECRET + "x").andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
        mvc.perform(post("/internal/test/tokens")
                        .header("X-Loadtest-Secret", SECRET + "x")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not json"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
    }

    @Test
    void rejectsAnEmptyBatch() throws Exception {
        mint(SECRET).andExpect(status().isBadRequest());
    }

    private String seedUser(String idPrefix, boolean synthetic) {
        return seedUser(idPrefix, synthetic, true);
    }

    private String seedUser(String idPrefix, boolean synthetic, boolean active) {
        var id = idPrefix + UUID.randomUUID();
        var user = User.builder()
                .id(id)
                .username("u_" + id.substring(id.length() - 12))
                .email("u_" + id.substring(id.length() - 12) + "@example.com")
                .passwordHash("unused")
                .status(UserStatus.PENDING)
                .locale("en")
                .createdAt(Instant.now())
                .synthetic(synthetic)
                .build();
        userStore.createPending(user, Duration.ofHours(1));
        if (active) {
            userStore.activate(user, Instant.now());
        }
        return id;
    }

    private ResultActions mint(String secret, String... userIds) throws Exception {
        var ids = userIds.length == 0 ? "" : "\"" + String.join("\",\"", userIds) + "\"";
        var request = post("/internal/test/tokens")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"userIds\":[" + ids + "]}");
        if (secret != null) {
            request.header("X-Loadtest-Secret", secret);
        }
        return mvc.perform(request);
    }

    private static Duration lifetime(String jwt) {
        var payload = new String(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]), StandardCharsets.UTF_8);
        long issuedAt = ((Number) JsonPath.read(payload, "$.iat")).longValue();
        long expiresAt = ((Number) JsonPath.read(payload, "$.exp")).longValue();
        return Duration.ofSeconds(expiresAt - issuedAt);
    }

    private static <T> T read(ResultActions result, String path) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), path);
    }
}
