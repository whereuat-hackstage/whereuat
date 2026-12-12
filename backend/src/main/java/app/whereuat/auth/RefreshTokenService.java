package app.whereuat.auth;

import app.whereuat.common.ApiException;
import app.whereuat.user.User;
import app.whereuat.user.UserStore;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

/**
 * Opaque refresh tokens, rotated on every use (design §11.2).
 * <pre>
 * refresh:{sha256(token)}     HASH    userId, familyId, issuedAt, usedAt   EX refreshTokenTtl
 * revoked-family:{familyId}   STRING  1                                    EX refreshTokenTtl
 * </pre>
 * Presenting an already-used token revokes its whole family (theft detection).
 */
@Component
@RequiredArgsConstructor
public class RefreshTokenService {
    private final SecureRandom random = new SecureRandom();
    private final StringRedisTemplate redis;
    private final UserStore userStore;
    private final AuthProperties properties;
    private final Clock clock;

    public record Rotation(User user, String refreshToken) {
    }

    public String issue(String userId) {
        return issue(userId, UUID.randomUUID().toString());
    }

    public Rotation rotate(String refreshToken) {
        var key = key(refreshToken);
        Map<Object, Object> stored = redis.opsForHash().entries(key);
        if (stored.isEmpty()) {
            throw ApiException.unauthorized("INVALID_REFRESH_TOKEN");
        }
        var userId = (String) stored.get("userId");
        var familyId = (String) stored.get("familyId");
        var issuedAt = Instant.parse((String) stored.get("issuedAt"));

        if (Boolean.TRUE.equals(redis.hasKey(revokedFamilyKey(familyId)))) {
            throw ApiException.unauthorized("INVALID_REFRESH_TOKEN");
        }
        var markedUsed = redis.opsForHash().putIfAbsent(key, "usedAt", clock.instant().toString());
        if (!markedUsed) {
            revokeFamily(familyId);
            throw ApiException.unauthorized("REFRESH_TOKEN_REUSED");
        }
        var user = userStore.findById(userId)
                .filter(User::isActive)
                .filter(found -> found.sessionsRevokedAt() == null || issuedAt.isAfter(found.sessionsRevokedAt()))
                .orElseThrow(() -> ApiException.unauthorized("INVALID_REFRESH_TOKEN"));
        return new Rotation(user, issue(userId, familyId));
    }

    /** Logout: revokes every token derived from this one. Unknown tokens are ignored. */
    public void revoke(String refreshToken) {
        var familyId = (String) redis.opsForHash().get(key(refreshToken), "familyId");
        if (familyId != null) {
            revokeFamily(familyId);
        }
    }

    private String issue(String userId, String familyId) {
        var bytes = new byte[32];
        random.nextBytes(bytes);
        var token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var key = key(token);
        redis.opsForHash().putAll(key, Map.of(
                "userId", userId,
                "familyId", familyId,
                "issuedAt", clock.instant().toString()));
        redis.expire(key, properties.refreshTokenTtl());
        return token;
    }

    private void revokeFamily(String familyId) {
        redis.opsForValue().set(revokedFamilyKey(familyId), "1", properties.refreshTokenTtl());
    }

    private static String key(String token) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return "refresh:" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String revokedFamilyKey(String familyId) {
        return "revoked-family:" + familyId;
    }
}
