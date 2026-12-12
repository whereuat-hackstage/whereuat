package app.whereuat.auth;

import app.whereuat.common.ApiException;
import app.whereuat.ratelimit.RateLimiter;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;

/**
 * 6-digit one-time codes for email verification and password reset (design §11.1).
 * <pre>
 * verify:{userId} / reset:{userId}   HASH  codeHash, attempts, sentAt   EX ttl
 * </pre>
 * Codes are stored only as HMAC-SHA256 hashes, burned after {@code maxAttempts} wrong guesses, and can be
 * re-sent at most once per cooldown and {@code maxSendsPerHour} times per hour.
 */
@Component
public class VerificationCodeService {
    private final SecureRandom random = new SecureRandom();
    private final StringRedisTemplate redis;
    private final RateLimiter rateLimiter;
    private final AuthProperties.Code settings;
    private final SecretKeySpec hmacKey;
    private final Clock clock;

    public VerificationCodeService(StringRedisTemplate redis, RateLimiter rateLimiter, AuthProperties properties,
                                   Clock clock) {
        this.redis = redis;
        this.rateLimiter = rateLimiter;
        this.settings = properties.code();
        this.hmacKey = new SecretKeySpec(properties.codeSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        this.clock = clock;
    }

    /**
     * Creates a new code, replacing any previous one. Returns empty when the cooldown or the hourly limit
     * prevents sending, so callers can stay silent (no account enumeration).
     */
    public Optional<String> issue(CodePurpose purpose, String userId) {
        var key = key(purpose, userId);
        var lastSent = (String) redis.opsForHash().get(key, "sentAt");
        var now = clock.instant();
        if (lastSent != null && Instant.parse(lastSent).plus(settings.resendCooldown()).isAfter(now)) {
            return Optional.empty();
        }
        if (!rateLimiter.tryAcquire("code-send-" + purpose.getKeyPrefix(), userId, settings.maxSendsPerHour(),
                Duration.ofHours(1))) {
            return Optional.empty();
        }
        var code = "%06d".formatted(random.nextInt(1_000_000));
        redis.opsForHash().putAll(key, Map.of(
                "codeHash", hash(userId, code),
                "attempts", "0",
                "sentAt", now.toString()));
        redis.expire(key, settings.ttl());
        return Optional.of(code);
    }

    /** Consumes the code if it matches; otherwise counts a failed attempt and throws {@code INVALID_CODE}. */
    public void verify(CodePurpose purpose, String userId, String code) {
        var key = key(purpose, userId);
        Map<Object, Object> stored = redis.opsForHash().entries(key);
        if (stored.isEmpty()) {
            throw ApiException.badRequest("INVALID_CODE");
        }
        var expected = (String) stored.get("codeHash");
        var matches = code != null && MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), hash(userId, code).getBytes(StandardCharsets.UTF_8));
        if (matches) {
            redis.delete(key);
            return;
        }
        Long attempts = redis.opsForHash().increment(key, "attempts", 1);
        if (attempts != null && attempts >= settings.maxAttempts()) {
            redis.delete(key);
            throw ApiException.badRequest("CODE_ATTEMPTS_EXCEEDED");
        }
        throw ApiException.badRequest("INVALID_CODE");
    }

    private String hash(String userId, String code) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(hmacKey);
            return HexFormat.of().formatHex(mac.doFinal((userId + ":" + code).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String key(CodePurpose purpose, String userId) {
        return purpose.getKeyPrefix() + ":" + userId;
    }
}
