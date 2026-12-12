package app.whereuat.group;

import app.whereuat.common.ApiException;
import app.whereuat.common.RedisWrites;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * Serializes membership changes of one user across replicas ({@code lock:membership:{userId}}). Join and leave
 * each write the user's group index and the group's member set, which live on different cluster slots; without
 * this, a concurrent join and leave by the same user can interleave and leave the two out of sync.
 */
@Component
@RequiredArgsConstructor
class MembershipLock {
    /** Upper bound for one join/leave; the lock expires on its own if a replica dies while holding it. */
    private static final Duration TTL = Duration.ofSeconds(5);
    private static final Duration WAIT = Duration.ofSeconds(3);

    private final StringRedisTemplate redis;

    <T> T withLock(String userId, Supplier<T> action) {
        var key = "lock:membership:" + userId;
        var token = UUID.randomUUID().toString();
        var deadline = System.nanoTime() + WAIT.toNanos();
        while (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, token, TTL))) {
            if (System.nanoTime() > deadline) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TRY_AGAIN");
            }
            sleep(ThreadLocalRandom.current().nextLong(5, 25));
        }
        try {
            return action.get();
        } finally {
            RedisWrites.deleteIfEquals(redis, key, token);
        }
    }

    void withLock(String userId, Runnable action) {
        withLock(userId, () -> {
            action.run();
            return null;
        });
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TRY_AGAIN");
        }
    }
}
