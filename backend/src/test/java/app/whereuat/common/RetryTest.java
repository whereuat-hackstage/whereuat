package app.whereuat.common;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RetryTest {

    @Test
    void retriesTransientRedisFailuresUntilTheActionSucceeds() {
        var calls = new AtomicInteger();

        Retry.withJitter("test", 4, Duration.ofMillis(1), () -> {
            if (calls.incrementAndGet() < 3) {
                throw new RedisConnectionFailureException("down");
            }
        });

        assertThat(calls).hasValue(3);
    }

    @Test
    void givesUpAfterTheLastAttempt() {
        var calls = new AtomicInteger();

        assertThatThrownBy(() -> Retry.withJitter("test", 4, Duration.ofMillis(1), () -> {
            calls.incrementAndGet();
            throw new RedisConnectionFailureException("down");
        })).isInstanceOf(RedisConnectionFailureException.class);

        assertThat(calls).hasValue(4);
    }

    @Test
    void doesNotRetryNonRedisErrors() {
        var calls = new AtomicInteger();

        assertThatThrownBy(() -> Retry.withJitter("test", 4, Duration.ofMillis(1), () -> {
            calls.incrementAndGet();
            throw new IllegalStateException("bug");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(calls).hasValue(1);
    }
}
