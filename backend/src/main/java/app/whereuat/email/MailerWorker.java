package app.whereuat.email;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.RedisStreamCommands.XAddOptions;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Drains the {@code email:outbox} stream (design §11.3).
 * <ul>
 *   <li>Only the holder of {@code lock:mailer} sends, so the provider's rate limit holds across replicas. The lock
 *       is renewed right before every send; a replica that lost it doesn't send.</li>
 *   <li>Every replica reads with its own consumer name, one entry at a time. Entries left unacknowledged by a
 *       replica that died mid-send are claimed once they've been idle for twice the lock TTL, so they're only
 *       re-sent when their previous owner can't still be sending them.</li>
 *   <li>Failed sends are re-queued; after {@code maxAttempts}, or if an entry can't be parsed, it goes to
 *       {@code email:dead} without the code, capped at {@value #DEAD_LETTER_MAX_LENGTH} entries.</li>
 * </ul>
 */
@Slf4j
@Component
public class MailerWorker implements SmartLifecycle {
    private static final String LOCK_KEY = "lock:mailer";
    private static final long DEAD_LETTER_MAX_LENGTH = 1_000;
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
    private final Duration sendInterval;
    private final Duration lockTtl;
    private final String consumer = "mailer-" + UUID.randomUUID();

    private volatile boolean running;
    private Thread worker;

    public MailerWorker(StringRedisTemplate redis, EmailRenderer renderer, EmailSender sender,
                        EmailProperties properties) {
        this.redis = redis;
        this.renderer = renderer;
        this.sender = sender;
        this.properties = properties;
        this.sendInterval = Duration.ofMillis(60_000L / Math.max(1, properties.maxPerMinute()));
        // Long enough that waiting between sends never lets the lock expire.
        var minimum = properties.lockTtl();
        var threeIntervals = sendInterval.multipliedBy(3);
        this.lockTtl = threeIntervals.compareTo(minimum) > 0 ? threeIntervals : minimum;
    }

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
        while (running) {
            try {
                if (!holdsLock()) {
                    sleep(Duration.ofSeconds(5));
                    continue;
                }
                if (!groupReady) {
                    ensureGroup();
                    groupReady = true;
                }
                var next = readNext();
                if (next == null) {
                    next = claimAbandoned();
                }
                if (next == null) {
                    sleep(properties.pollInterval());
                    continue;
                }
                if (process(next)) {
                    sleep(sendInterval);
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

    private boolean holdsLock() {
        if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(LOCK_KEY, consumer, lockTtl))) {
            log.info("This replica is now the mailer leader");
            return true;
        }
        Long renewed = redis.execute(RENEW_LOCK, List.of(LOCK_KEY), consumer, Long.toString(lockTtl.toMillis()));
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

    private MapRecord<String, Object, Object> readNext() {
        List<MapRecord<String, Object, Object>> records = redis.opsForStream().read(
                Consumer.from(EmailOutbox.GROUP, consumer),
                StreamReadOptions.empty().count(1),
                StreamOffset.create(EmailOutbox.STREAM, ReadOffset.lastConsumed()));
        return records == null || records.isEmpty() ? null : records.getFirst();
    }

    /** XPENDING + XCLAIM with a minimum idle time (same effect as XAUTOCLAIM, which Spring Data Redis lacks). */
    private MapRecord<String, Object, Object> claimAbandoned() {
        var minIdle = lockTtl.multipliedBy(2);
        var pending = redis.opsForStream().pending(EmailOutbox.STREAM, EmailOutbox.GROUP, Range.unbounded(), 1, minIdle);
        if (pending == null || pending.isEmpty()) {
            return null;
        }
        PendingMessage abandoned = pending.get(0);
        List<MapRecord<String, Object, Object>> claimed = redis.opsForStream().claim(
                EmailOutbox.STREAM, EmailOutbox.GROUP, consumer, minIdle, abandoned.getId());
        if (claimed == null || claimed.isEmpty()) {
            return null;
        }
        log.info("Claimed email {} abandoned by {}", abandoned.getId(), abandoned.getConsumerName());
        return claimed.getFirst();
    }

    /** Returns {@code true} if a send was attempted (so the worker should respect the send rate). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private boolean process(MapRecord<String, Object, Object> record) {
        var fields = (Map<String, String>) (Map) record.getValue();
        OutboxEmail email;
        try {
            email = OutboxEmail.fromFields(fields);
        } catch (RuntimeException exception) {
            log.warn("Dropping unreadable outbox entry {} to {}: {}", record.getId(), EmailOutbox.DEAD_LETTER_STREAM,
                    exception.getMessage());
            deadLetter(withoutCode(fields));
            complete(record.getId());
            return false;
        }
        if (!holdsLock()) {
            // Lost leadership while waiting: leave the entry pending; the new leader claims it once it's idle.
            return false;
        }
        try {
            sender.send(renderer.render(email));
            log.info("Sent {} email (attempt {})", email.type(), email.attempts() + 1);
        } catch (Exception exception) {
            var next = email.nextAttempt();
            if (next.attempts() >= properties.maxAttempts()) {
                log.warn("Sending {} email failed {} times, moving to {}: {}",
                        email.type(), next.attempts(), EmailOutbox.DEAD_LETTER_STREAM, exception.getMessage());
                deadLetter(withoutCode(next.toFields()));
            } else {
                log.warn("Sending {} email failed (attempt {}), re-queued: {}",
                        email.type(), next.attempts(), exception.getMessage());
                redis.opsForStream().add(StreamRecords.newRecord().in(EmailOutbox.STREAM).ofMap(next.toFields()));
            }
        }
        complete(record.getId());
        return true;
    }

    private void complete(RecordId id) {
        redis.opsForStream().acknowledge(EmailOutbox.STREAM, EmailOutbox.GROUP, id);
        redis.opsForStream().delete(EmailOutbox.STREAM, id);
    }

    private void deadLetter(Map<String, String> fields) {
        redis.opsForStream().add(StreamRecords.newRecord().in(EmailOutbox.DEAD_LETTER_STREAM).ofMap(fields),
                XAddOptions.maxlen(DEAD_LETTER_MAX_LENGTH).approximateTrimming(true));
    }

    /** Codes are useless once delivery failed and must not linger in Redis. */
    private static Map<String, String> withoutCode(Map<String, String> fields) {
        var copy = new HashMap<>(fields);
        copy.remove("code");
        return copy;
    }

    /** Lets another replica take over immediately instead of waiting for the lock to expire. */
    private void releaseLock() {
        // Clear the interrupt from stop(), otherwise the Redis client aborts this last command.
        Thread.interrupted();
        try {
            redis.execute(RELEASE_LOCK, List.of(LOCK_KEY), consumer);
            // DELCONSUMER drops the consumer's pending entries, so only remove it when it has none.
            var self = Consumer.from(EmailOutbox.GROUP, consumer);
            var pending = redis.opsForStream().pending(EmailOutbox.STREAM, self, Range.unbounded(), 1);
            if (pending != null && pending.isEmpty()) {
                redis.opsForStream().deleteConsumer(EmailOutbox.STREAM, self);
            }
        } catch (RuntimeException exception) {
            log.debug("Could not release mailer lock: {}", exception.getMessage());
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }
}
