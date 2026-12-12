package app.whereuat.email;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Drains the {@code email:outbox} stream. Exactly one replica sends at a time: the holder of the
 * {@code lock:mailer} key, so the provider's rate limit is respected across the whole deployment.
 * Failed sends are retried by re-queueing; after {@code maxAttempts} they go to {@code email:dead}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MailerWorker implements SmartLifecycle {
    private static final String LOCK_KEY = "lock:mailer";
    private static final String CONSUMER = "mailer-leader";
    private static final Duration LOCK_TTL = Duration.ofSeconds(30);
    private static final RedisScript<Long> RENEW_LOCK = RedisScript.of(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('PEXPIRE', KEYS[1], ARGV[2]) else return 0 end",
            Long.class);
    private static final RedisScript<Long> RELEASE_LOCK = RedisScript.of(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;
    private final EmailRenderer renderer;
    private final EmailSender sender;
    private final EmailProperties properties;

    private final String instanceId = UUID.randomUUID().toString();
    private volatile boolean running;
    private Thread worker;

    @Override
    public void start() {
        running = true;
        worker = Thread.ofVirtual().name("mailer-worker").start(this::loop);
    }

    @Override
    public void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
            try {
                worker.join(Duration.ofSeconds(5));
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void loop() {
        var groupReady = false;
        var pendingRecovered = false;
        while (running) {
            try {
                if (!holdsLock()) {
                    pendingRecovered = false;
                    sleep(Duration.ofSeconds(5));
                    continue;
                }
                if (!groupReady) {
                    ensureGroup();
                    groupReady = true;
                }
                // After becoming leader, first drain entries a previous leader read but never acknowledged.
                var batch = read(pendingRecovered ? ReadOffset.lastConsumed() : ReadOffset.from("0"));
                if (!pendingRecovered && batch.isEmpty()) {
                    pendingRecovered = true;
                    continue;
                }
                if (batch.isEmpty()) {
                    sleep(properties.pollInterval());
                    continue;
                }
                for (var record : batch) {
                    if (!running) {
                        break;
                    }
                    process(record);
                    sleep(Duration.ofMillis(60_000L / Math.max(1, properties.maxPerMinute())));
                }
            } catch (Exception exception) {
                if (running) {
                    log.warn("Mailer loop error, retrying shortly: {}", exception.getMessage());
                    sleep(Duration.ofSeconds(5));
                }
            }
        }
        releaseLock();
    }

    /** Lets another replica take over immediately instead of waiting for the lock to expire. */
    private void releaseLock() {
        // Clear the interrupt from stop(), otherwise the Redis client aborts this last command.
        Thread.interrupted();
        try {
            redis.execute(RELEASE_LOCK, List.of(LOCK_KEY), instanceId);
        } catch (RuntimeException exception) {
            log.debug("Could not release mailer lock: {}", exception.getMessage());
        }
    }

    private boolean holdsLock() {
        if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(LOCK_KEY, instanceId, LOCK_TTL))) {
            log.info("This replica is now the mailer leader");
            return true;
        }
        Long renewed = redis.execute(RENEW_LOCK, List.of(LOCK_KEY), instanceId, Long.toString(LOCK_TTL.toMillis()));
        return renewed != null && renewed == 1L;
    }

    private void ensureGroup() {
        try {
            redis.opsForStream().createGroup(EmailOutbox.STREAM, ReadOffset.from("0"), EmailOutbox.GROUP);
        } catch (RedisSystemException exception) {
            var cause = NestedExceptionUtils.getMostSpecificCause(exception).getMessage();
            if (cause == null || !cause.contains("BUSYGROUP")) {
                throw exception;
            }
        }
    }

    private List<MapRecord<String, Object, Object>> read(ReadOffset offset) {
        List<MapRecord<String, Object, Object>> records = redis.opsForStream().read(
                Consumer.from(EmailOutbox.GROUP, CONSUMER),
                StreamReadOptions.empty().count(10),
                StreamOffset.create(EmailOutbox.STREAM, offset));
        return records == null ? List.of() : records;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void process(MapRecord<String, Object, Object> record) {
        var email = OutboxEmail.fromFields((Map<String, String>) (Map) record.getValue());
        try {
            sender.send(renderer.render(email));
            log.info("Sent {} email (attempt {})", email.type(), email.attempts() + 1);
        } catch (Exception exception) {
            var next = email.nextAttempt();
            var target = next.attempts() >= properties.maxAttempts() ? EmailOutbox.DEAD_LETTER_STREAM : EmailOutbox.STREAM;
            log.warn("Sending {} email failed (attempt {}), moving to {}: {}",
                    email.type(), next.attempts(), target, exception.getMessage());
            redis.opsForStream().add(StreamRecords.newRecord().in(target).ofMap(next.toFields()));
        }
        redis.opsForStream().acknowledge(EmailOutbox.STREAM, EmailOutbox.GROUP, record.getId());
        redis.opsForStream().delete(EmailOutbox.STREAM, record.getId());
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }
}
