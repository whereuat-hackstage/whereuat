package app.whereuat.common;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Small atomic single-key operations shared by the Redis stores. */
public final class RedisWrites {
    private static final RedisScript<Long> DELETE_IF_EQUALS = RedisScript.of(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) else return 0 end",
            Long.class);
    private static final RedisScript<Long> HSET_WITH_TTL = RedisScript.of(
            "redis.call('HSET', KEYS[1], unpack(ARGV, 2)); return redis.call('PEXPIRE', KEYS[1], ARGV[1])",
            Long.class);

    private RedisWrites() {
    }

    /**
     * Write + expiry in one step, so a failure between the write and the {@code EXPIRE} can't leave a key that
     * never expires.
     */
    public static void hsetWithTtl(StringRedisTemplate redis, String key, Map<String, String> fields, Duration ttl) {
        var args = new ArrayList<String>(fields.size() * 2 + 1);
        args.add(Long.toString(ttl.toMillis()));
        fields.forEach((field, value) -> {
            args.add(field);
            args.add(value);
        });
        redis.execute(HSET_WITH_TTL, List.of(key), args.toArray());
    }

    /** Deletes {@code key} only if it still holds {@code expected}, so a newer owner's value is never removed. */
    public static void deleteIfEquals(StringRedisTemplate redis, String key, String expected) {
        redis.execute(DELETE_IF_EQUALS, List.of(key), expected);
    }
}
