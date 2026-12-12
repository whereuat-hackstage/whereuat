package app.whereuat.beacon;

import app.whereuat.common.RedisWrites;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Bluetooth beacon ids (design §8.8). Every user's phone advertises one random id; phones that see it report it, and
 * the server maps it back to the user.
 * <pre>
 * user:{userId}       HASH    beaconId     the user's id, created on first use
 * beacon:{beaconId}   STRING  userId
 * </pre>
 * Ids are 8 random bytes as 16 lowercase hex characters: short enough for a Bluetooth advertisement, and too many
 * to guess. Lookups are cached per replica, since an id never changes owner.
 */
@Component
@RequiredArgsConstructor
public class BeaconStore {
    public static final Pattern ID = Pattern.compile("[0-9a-f]{16}");
    private static final Duration CACHE_TTL = Duration.ofMinutes(10);
    /** Enough for every user at the festival; beyond it the cache starts over rather than growing. */
    private static final int CACHE_LIMIT = 250_000;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final StringRedisTemplate redis;
    private final Clock clock;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    private record Cached(String userId, long expiresAt) {
    }

    /** The user's beacon id, created the first time. */
    public String beaconOf(String userId) {
        var existing = (String) redis.opsForHash().get(userKey(userId), "beaconId");
        if (existing != null) {
            return existing;
        }
        while (true) {
            var candidate = HexFormat.of().formatHex(randomBytes());
            if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(beaconKey(candidate), userId))) {
                continue; // Taken: 2^64 ids make this practically never happen.
            }
            if (redis.opsForHash().putIfAbsent(userKey(userId), "beaconId", candidate)) {
                return candidate;
            }
            // Another request created one at the same time: keep that one.
            RedisWrites.deleteIfEquals(redis, beaconKey(candidate), userId);
            return (String) redis.opsForHash().get(userKey(userId), "beaconId");
        }
    }

    /** Owner of a beacon id, if any. */
    public Optional<String> userOf(String beaconId) {
        var now = clock.millis();
        var cached = cache.get(beaconId);
        if (cached != null && cached.expiresAt() > now) {
            return Optional.of(cached.userId());
        }
        var userId = redis.opsForValue().get(beaconKey(beaconId));
        if (userId == null) {
            cache.remove(beaconId);
            return Optional.empty();
        }
        if (cache.size() >= CACHE_LIMIT) {
            cache.clear();
        }
        cache.put(beaconId, new Cached(userId, now + CACHE_TTL.toMillis()));
        return Optional.of(userId);
    }

    /** Removes the user's beacon id (account deletion); other replicas' caches drop it within 10 minutes. */
    public void forget(String userId) {
        var beaconId = (String) redis.opsForHash().get(userKey(userId), "beaconId");
        if (beaconId != null) {
            RedisWrites.deleteIfEquals(redis, beaconKey(beaconId), userId);
            cache.remove(beaconId);
        }
    }

    private static byte[] randomBytes() {
        var bytes = new byte[8];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static String userKey(String userId) {
        return "user:" + userId;
    }

    private static String beaconKey(String beaconId) {
        return "beacon:" + beaconId;
    }
}
