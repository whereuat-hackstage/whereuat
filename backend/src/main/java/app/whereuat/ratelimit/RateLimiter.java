package app.whereuat.ratelimit;

import app.whereuat.common.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * Fixed-window rate limiter shared by all replicas: {@code ratelimit:{scope}:{id}} counter with a TTL.
 * Only per-account limits live here; per-IP throttling belongs at the deployment edge.
 */
@Component
@RequiredArgsConstructor
public class RateLimiter {
    /** INCR and set the window expiry atomically, so a counter can never be left without a TTL. */
    private static final RedisScript<Long> INCREMENT = RedisScript.of(
            "local count = redis.call('INCR', KEYS[1]) "
                    + "if count == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end "
                    + "return count",
            Long.class);

    private final StringRedisTemplate redis;

    /** Counts one attempt and returns {@code true} while the limit for the current window isn't exceeded. */
    public boolean tryAcquire(String scope, String id, int limit, Duration window) {
        Long count = redis.execute(INCREMENT, List.of("ratelimit:" + scope + ":" + id), Long.toString(window.toMillis()));
        return count != null && count <= limit;
    }

    public void acquireOrThrow(String scope, String id, int limit, Duration window) {
        if (!tryAcquire(scope, id, limit, window)) {
            throw ApiException.tooManyRequests("RATE_LIMITED");
        }
    }
}
