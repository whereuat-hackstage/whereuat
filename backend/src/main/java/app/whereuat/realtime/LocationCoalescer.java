package app.whereuat.realtime;

import app.whereuat.location.LocationUpdate;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Buffers updates per watcher and sends each watcher at most one {@code /user/queue/locations} frame per second,
 * with the latest position of every member (design §8.2.4, §9.3.2).
 */
@Component
@RequiredArgsConstructor
public class LocationCoalescer {
    public static final String QUEUE = "/queue/locations";
    private static final Duration TICK = Duration.ofSeconds(1);

    private final Watchers watchers;
    private final SimpMessagingTemplate messaging;
    private final RealtimeScheduler scheduler;
    /** watcher userId -> member userId -> pending update; each buffer is only touched inside compute/remove. */
    private final Map<String, Map<String, LocationUpdate>> pending = new ConcurrentHashMap<>();

    @PostConstruct
    void start() {
        scheduler.every(TICK, this::flush);
    }

    /** A member's update arrived on a group channel: queue it for that group's local watchers (not the member). */
    void add(LocationUpdate update) {
        var groupId = update.groupIds().getFirst();
        for (var watcherId : watchers.watchingUsers(groupId)) {
            if (!watcherId.equals(update.userId())) {
                pending.compute(watcherId, (id, buffer) -> {
                    var result = buffer == null ? new LinkedHashMap<String, LocationUpdate>() : buffer;
                    result.merge(update.userId(), update, LocationUpdate::merge);
                    return result;
                });
            }
        }
    }

    void flush() {
        for (var watcherId : pending.keySet()) {
            var buffer = pending.remove(watcherId);
            if (buffer != null) {
                messaging.convertAndSendToUser(watcherId, QUEUE, List.copyOf(buffer.values()));
            }
        }
    }
}
