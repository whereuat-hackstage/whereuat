package app.whereuat.email;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * The API never calls the email provider directly: it appends to the {@code email:outbox} stream and the
 * {@link MailerWorker} sends at the allowed rate (design §11.3).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EmailOutbox {
    public static final String STREAM = "email:outbox";
    public static final String DEAD_LETTER_STREAM = "email:dead";
    public static final String GROUP = "mailer";

    private final StringRedisTemplate redis;

    public void enqueue(OutboxEmail email) {
        redis.opsForStream().add(StreamRecords.newRecord().in(STREAM).ofMap(email.toFields()));
        log.debug("Queued {} email", email.type());
    }
}
