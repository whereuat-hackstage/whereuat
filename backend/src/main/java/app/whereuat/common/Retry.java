package app.whereuat.common;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Retries idempotent Redis operations that span several keys (and therefore can't be one transaction on a
 * cluster) with exponential backoff and full jitter.
 */
@Slf4j
public final class Retry {
    private Retry() {
    }

    public static void withJitter(String operation, int maxAttempts, Duration baseDelay, Runnable action) {
        for (int attempt = 1; ; attempt++) {
            try {
                action.run();
                return;
            } catch (DataAccessException exception) {
                if (attempt >= maxAttempts) {
                    throw exception;
                }
                var cap = baseDelay.toMillis() << (attempt - 1);
                var delay = ThreadLocalRandom.current().nextLong(cap + 1);
                log.warn("{} failed (attempt {}/{}), retrying in {} ms: {}",
                        operation, attempt, maxAttempts, delay, exception.getMessage());
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw exception;
                }
            }
        }
    }
}
