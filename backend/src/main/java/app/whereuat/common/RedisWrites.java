package app.whereuat.common;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Single-key write + expiry in one atomic step, so a failure between the write and the {@code EXPIRE}
 * can't leave a key that never expires.
 */
public final class RedisWrites {
    private static final RedisScript<Long> HSET_WITH_TTL = RedisScript.of(
            "redis.call('HSET', KEYS[1], unpack(ARGV, 2)); return redis.call('PEXPIRE', KEYS[1], ARGV[1])",
            Long.class);

    private RedisWrites() {
    }

    public static void hsetWithTtl(StringRedisTemplate redis, String key, Map<String, String> fields, Duration ttl) {
        var args = new ArrayList<String>(fields.size() * 2 + 1);
        args.add(Long.toString(ttl.toMillis()));
        fields.forEach((field, value) -> {
            args.add(field);
            args.add(value);
        });
        redis.execute(HSET_WITH_TTL, List.of(key), args.toArray());
    }
}
