package app.whereuat.realtime;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Periodic real-time work (coalescer flush, watch and presence refresh). Kept off the STOMP heartbeat scheduler so
 * a slow flush can't delay heartbeats, and not a bean of type {@code Executor}, which would replace Spring Boot's
 * default task executor.
 */
@Slf4j
@Component
class RealtimeScheduler {
    private final ScheduledExecutorService executor =
            Executors.newScheduledThreadPool(2, Thread.ofPlatform().name("realtime-", 0).daemon().factory());

    void every(Duration period, Runnable task) {
        executor.scheduleAtFixedRate(() -> {
            try {
                task.run();
            } catch (RuntimeException exception) {
                // An exception would cancel all later runs of the task.
                log.warn("Real-time task failed", exception);
            }
        }, period.toMillis(), period.toMillis(), TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
