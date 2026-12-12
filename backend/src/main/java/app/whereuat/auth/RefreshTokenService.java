package app.whereuat.auth;

import app.whereuat.common.ApiException;
import app.whereuat.common.RedisWrites;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

    /** A refresh token and the family (session) it belongs to. */
    public record Session(String id, String refreshToken) {
    }

    public record Rotation(User user, Session session) {
    }

    public Session issue(String userId) {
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

        if (isRevoked(familyId)) {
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

    /** Logout: revokes every token derived from this one and returns the ended session. Unknown tokens are ignored. */
    public Optional<SessionsRevokedEvent> revoke(String refreshToken) {
        var stored = redis.<String, String>opsForHash().multiGet(key(refreshToken), List.of("familyId", "userId"));
        if (stored.get(0) == null || stored.get(1) == null) {
            return Optional.empty();
        }
        revokeFamily(stored.get(0));
        return Optional.of(new SessionsRevokedEvent(stored.get(1), stored.get(0)));
    }

    /** Whether the session was logged out or caught reusing a token. */
    public boolean isRevoked(String familyId) {
        return Boolean.TRUE.equals(redis.hasKey(revokedFamilyKey(familyId)));
    }

    private Session issue(String userId, String familyId) {
        var bytes = new byte[32];
        random.nextBytes(bytes);
        var token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        RedisWrites.hsetWithTtl(redis, key(token), Map.of(
                "userId", userId,
                "familyId", familyId,
                "issuedAt", clock.instant().toString()), properties.refreshTokenTtl());
        return new Session(familyId, token);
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
