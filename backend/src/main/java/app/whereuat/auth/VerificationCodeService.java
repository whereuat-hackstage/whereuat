package app.whereuat.auth;

import app.whereuat.common.ApiException;
import app.whereuat.ratelimit.RateLimiter;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/**
 * 6-digit one-time codes for email verification and password reset (design §11.1).
 * <pre>
 * verify:{userId} / reset:{userId}   HASH  codeHash, attempts, sentAt (epoch ms)   EX ttl
 * </pre>
 * Codes are stored only as HMAC-SHA256 hashes. Issuing and verifying are each one Lua script, so concurrent
 * requests can't produce two valid codes, use one code twice, or get more than {@code maxAttempts} guesses.
 */
@Component
public class VerificationCodeService {
    /** Returns 1 and stores the code unless the previous one was sent less than the cooldown ago (then 0). */
    private static final RedisScript<Long> ISSUE = RedisScript.of("""
            local sentAt = redis.call('HGET', KEYS[1], 'sentAt')
            if sentAt and tonumber(ARGV[2]) - tonumber(sentAt) < tonumber(ARGV[3]) then return 0 end
            redis.call('HSET', KEYS[1], 'codeHash', ARGV[1], 'attempts', '0', 'sentAt', ARGV[2])
            redis.call('PEXPIRE', KEYS[1], ARGV[4])
            return 1
            """, Long.class);

    /** 1 = valid (consumed), 0 = wrong, -1 = no code, -2 = wrong and attempts exhausted (code burned). */
    private static final RedisScript<Long> VERIFY = RedisScript.of("""
            local expected = redis.call('HGET', KEYS[1], 'codeHash')
            if not expected then return -1 end
            if expected == ARGV[1] then redis.call('DEL', KEYS[1]) return 1 end
            if redis.call('HINCRBY', KEYS[1], 'attempts', 1) >= tonumber(ARGV[2]) then
              redis.call('DEL', KEYS[1])
              return -2
            end
            return 0
            """, Long.class);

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
        if (!rateLimiter.tryAcquire("code-send-" + purpose.getKeyPrefix(), userId, settings.maxSendsPerHour(),
                Duration.ofHours(1))) {
            return Optional.empty();
        }
        var code = "%06d".formatted(random.nextInt(1_000_000));
        Long issued = redis.execute(ISSUE, List.of(key(purpose, userId)),
                hash(userId, code),
                Long.toString(clock.millis()),
                Long.toString(settings.resendCooldown().toMillis()),
                Long.toString(settings.ttl().toMillis()));
        return issued != null && issued == 1L ? Optional.of(code) : Optional.empty();
    }

    /** Consumes the code if it matches; otherwise counts a failed attempt and throws. */
    public void verify(CodePurpose purpose, String userId, String code) {
        Long result = redis.execute(VERIFY, List.of(key(purpose, userId)),
                hash(userId, code), Integer.toString(settings.maxAttempts()));
        if (result == null || result != 1L) {
            throw ApiException.badRequest(result != null && result == -2L ? "CODE_ATTEMPTS_EXCEEDED" : "INVALID_CODE");
        }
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
