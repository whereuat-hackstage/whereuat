package app.whereuat.user;

import app.whereuat.common.RedisWrites;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Redis layout (design §11.4):
 * <pre>
 * user:{userId}         HASH    username, email, passwordHash, status, locale, createdAt, emailVerifiedAt, sessionsRevokedAt,
 *                               phone (optional)
 *                               (+ synthetic=true on load-test users)
 * username:{username}   STRING  userId
 * email:{email}         STRING  userId
 * </pre>
 * Only single-key commands are used so it stays cluster-safe on Azure Managed Redis.
 */
@Component
@RequiredArgsConstructor
public class RedisUserStore implements UserStore {
    private final StringRedisTemplate redis;

    @Override
    public Optional<User> findById(String id) {
        Map<Object, Object> hash = redis.opsForHash().entries(userKey(id));
        if (hash.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(fromHash(id, hash));
    }

    @Override
    public Optional<User> findByUsername(String username) {
        return Optional.ofNullable(redis.opsForValue().get(usernameKey(username))).flatMap(this::findById);
    }

    @Override
    public Optional<User> findByEmail(String email) {
        return Optional.ofNullable(redis.opsForValue().get(emailKey(email))).flatMap(this::findById);
    }

    @Override
    public boolean claimUsername(String username, String userId, Duration ttl) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(usernameKey(username), userId, ttl));
    }

    @Override
    public boolean claimEmail(String email, String userId, Duration ttl) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(emailKey(email), userId, ttl));
    }

    @Override
    public void releaseUsername(String username, String userId) {
        RedisWrites.deleteIfEquals(redis, usernameKey(username), userId);
    }

    @Override
    public void releaseEmail(String email, String userId) {
        RedisWrites.deleteIfEquals(redis, emailKey(email), userId);
    }

    @Override
    public void createPending(User user, Duration ttl) {
        RedisWrites.hsetWithTtl(redis, userKey(user.id()), toHash(user), ttl);
    }

    @Override
    public void activate(User user, Instant verifiedAt) {
        // Index keys first: if a later step fails, the user is still PENDING and a retry completes the activation.
        redis.persist(usernameKey(user.username()));
        redis.persist(emailKey(user.email()));
        var key = userKey(user.id());
        redis.opsForHash().putAll(key, Map.of(
                "status", UserStatus.ACTIVE.name(),
                "emailVerifiedAt", verifiedAt.toString()));
        redis.persist(key);
    }

    @Override
    public void updatePassword(String userId, String passwordHash) {
        redis.opsForHash().put(userKey(userId), "passwordHash", passwordHash);
    }

    @Override
    public void updatePhone(String userId, String phone) {
        if (phone == null) {
            redis.opsForHash().delete(userKey(userId), "phone");
        } else {
            redis.opsForHash().put(userKey(userId), "phone", phone);
        }
    }

    @Override
    public void revokeSessions(String userId, Instant at) {
        redis.opsForHash().put(userKey(userId), "sessionsRevokedAt", at.toString());
    }

    @Override
    public void delete(User user) {
        redis.delete(userKey(user.id()));
        releaseUsername(user.username(), user.id());
        releaseEmail(user.email(), user.id());
    }

    private static String userKey(String id) {
        return "user:" + id;
    }

    private static String usernameKey(String username) {
        return "username:" + username;
    }

    private static String emailKey(String email) {
        return "email:" + email;
    }

    private static Map<String, String> toHash(User user) {
        var hash = new HashMap<String, String>();
        hash.put("username", user.username());
        hash.put("email", user.email());
        hash.put("passwordHash", user.passwordHash());
        hash.put("status", user.status().name());
        hash.put("locale", user.locale());
        hash.put("createdAt", user.createdAt().toString());
        if (user.emailVerifiedAt() != null) {
            hash.put("emailVerifiedAt", user.emailVerifiedAt().toString());
        }
        if (user.sessionsRevokedAt() != null) {
            hash.put("sessionsRevokedAt", user.sessionsRevokedAt().toString());
        }
        if (user.phone() != null) {
            hash.put("phone", user.phone());
        }
        if (user.synthetic()) {
            hash.put("synthetic", "true");
        }
        return hash;
    }

    private static User fromHash(String id, Map<Object, Object> hash) {
        return User.builder()
                .id(id)
                .username((String) hash.get("username"))
                .email((String) hash.get("email"))
                .passwordHash((String) hash.get("passwordHash"))
                .status(UserStatus.valueOf((String) hash.get("status")))
                .locale((String) hash.getOrDefault("locale", "en"))
                .createdAt(parseInstant(hash.get("createdAt")))
                .emailVerifiedAt(parseInstant(hash.get("emailVerifiedAt")))
                .sessionsRevokedAt(parseInstant(hash.get("sessionsRevokedAt")))
                .phone((String) hash.get("phone"))
                .synthetic("true".equals(hash.get("synthetic")))
                .build();
    }

    private static Instant parseInstant(Object value) {
        return value == null ? null : Instant.parse((String) value);
    }
}
