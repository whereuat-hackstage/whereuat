package app.whereuat.loadtest;

import app.whereuat.auth.AccessTokenService;
import app.whereuat.common.ApiException;
import app.whereuat.loadtest.dto.LoadTestTokenResponse;
import app.whereuat.user.User;
import app.whereuat.user.UserStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Mints access tokens for seeded load-test users without a password (design §17.2, §17.7).
 * The bean only exists when {@code whereuat.loadtest.enabled=true}.
 */
@Slf4j
@Service
@ConditionalOnProperty(name = "whereuat.loadtest.enabled", havingValue = "true")
public class LoadTestTokenService {
    static final String SYNTHETIC_ID_PREFIX = "synth-";
    private static final int MIN_SECRET_LENGTH = 32;
    // Access tokens aren't revocation-checked, so a minted token must not outlive a test day.
    private static final Duration MAX_TOKEN_TTL = Duration.ofHours(24);

    private final UserStore userStore;
    private final AccessTokenService accessTokens;
    private final LoadTestProperties properties;
    private final Clock clock;
    private final byte[] secret;

    public LoadTestTokenService(UserStore userStore, AccessTokenService accessTokens, LoadTestProperties properties,
                                Clock clock) {
        if (properties.secret() == null || properties.secret().length() < MIN_SECRET_LENGTH) {
            throw new IllegalStateException(
                    "whereuat.loadtest.secret must be at least " + MIN_SECRET_LENGTH + " characters when enabled");
        }
        var ttl = properties.tokenTtl();
        if (ttl == null || ttl.isNegative() || ttl.isZero() || ttl.compareTo(MAX_TOKEN_TTL) > 0) {
            throw new IllegalStateException("whereuat.loadtest.token-ttl must be between 0 and " + MAX_TOKEN_TTL);
        }
        this.userStore = userStore;
        this.accessTokens = accessTokens;
        this.properties = properties;
        this.clock = clock;
        this.secret = properties.secret().getBytes(StandardCharsets.UTF_8);
        log.warn("Load-test token endpoint is ENABLED; disable it after the test run");
    }

    public void checkSecret(String providedSecret) {
        if (providedSecret == null
                || !MessageDigest.isEqual(secret, providedSecret.getBytes(StandardCharsets.UTF_8))) {
            throw ApiException.unauthorized("UNAUTHORIZED");
        }
    }

    public LoadTestTokenResponse mint(List<String> userIds) {
        // Resolve every user before minting any token, so one bad id refuses the whole batch.
        var users = userIds.stream().distinct().map(this::requireSyntheticUser).toList();
        var tokens = new LinkedHashMap<String, String>();
        users.forEach(user -> tokens.put(user.id(), accessTokens.issue(user, properties.tokenTtl())));
        log.info("Minted {} load-test tokens", tokens.size());
        return new LoadTestTokenResponse(tokens, clock.instant().plus(properties.tokenTtl()));
    }

    /** Both checks, so a real account can't be used even if someone sets the flag on it. */
    private User requireSyntheticUser(String userId) {
        return userStore.findById(userId)
                .filter(user -> user.synthetic() && user.isActive() && user.id().startsWith(SYNTHETIC_ID_PREFIX))
                .orElseThrow(() -> ApiException.forbidden("NOT_SYNTHETIC_USER"));
    }
}
