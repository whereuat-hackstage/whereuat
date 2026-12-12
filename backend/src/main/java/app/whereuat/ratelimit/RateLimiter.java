package app.whereuat.ratelimit;

import app.whereuat.common.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Fixed-window rate limiter shared by all replicas: {@code ratelimit:{scope}:{id}} counter with a TTL.
 */
@Component
@RequiredArgsConstructor
public class RateLimiter {
    private final StringRedisTemplate redis;

    /** Counts one attempt and returns {@code true} while the limit for the current window isn't exceeded. */
    public boolean tryAcquire(String scope, String id, int limit, Duration window) {
        var key = "ratelimit:" + scope + ":" + id;
        Long count = redis.opsForValue().increment(key);
        if (count != null && count == 1L) {
            redis.expire(key, window);
        }
        return count != null && count <= limit;
    }

    public void acquireOrThrow(String scope, String id, int limit, Duration window) {
        if (!tryAcquire(scope, id, limit, window)) {
            throw ApiException.tooManyRequests("RATE_LIMITED");
        }
    }
}
