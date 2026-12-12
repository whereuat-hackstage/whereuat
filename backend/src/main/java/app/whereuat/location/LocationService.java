package app.whereuat.location;

import app.whereuat.common.RedisWrites;
import app.whereuat.group.GroupStore;
import app.whereuat.group.Member;
import app.whereuat.realtime.StompGuard;
import app.whereuat.realtime.Watchers;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Location ingest, throttled persistence and delivery to watchers on this replica (design §8, §9.3). */
@Service
@RequiredArgsConstructor
public class LocationService {
    static final String QUEUE = "/queue/locations";
    private static final Duration MIN_INTERVAL = Duration.ofSeconds(4);
    private static final Duration WRITE_INTERVAL = Duration.ofSeconds(15);
    private static final Duration LOCATION_TTL = Duration.ofDays(1);

    private final StringRedisTemplate redis;
    private final GroupStore groupStore;
    private final Watchers watchers;
    private final SimpMessagingTemplate messaging;
    private final Clock clock;
    private final MeterRegistry meters;
    private final Map<String, Throttle> throttles = new ConcurrentHashMap<>();

    /** Last accepted and last saved time per user; {@code admitted}/{@code save} describe the latest message. */
    private record Throttle(Instant accepted, Instant written, boolean admitted, boolean save) {
    }

    public void ingest(String userId, LocationMessage message) {
        var now = clock.instant();
        // Atomic per user: one session's frames are handled on several threads at once.
        var throttle = throttles.compute(userId, (id, last) -> {
            if (last != null && now.isBefore(last.accepted().plus(MIN_INTERVAL))) {
                return new Throttle(last.accepted(), last.written(), false, false);
            }
            var save = last == null || !now.isBefore(last.written().plus(WRITE_INTERVAL));
            return new Throttle(now, save ? now : last.written(), true, save);
        });
        if (!throttle.admitted()) {
            // Dropped silently; the count shows how often clients send faster than MIN_INTERVAL.
            meters.counter("whereuat.location.throttled").increment();
            return;
        }

        var location = new Member.Location(round(message.lat()), round(message.lng()), message.acc(), message.bat(),
                Instant.ofEpochSecond(now.getEpochSecond()));
        if (throttle.save()) {
            save(userId, location);
        }
        watchers.watchersOf(groupStore.userGroupIds(userId)).forEach((watcherId, groupIds) -> {
            if (!watcherId.equals(userId)) {
                messaging.convertAndSendToUser(watcherId, QUEUE, List.of(LocationUpdate.of(groupIds, userId, location)));
            }
        });
    }

    /** Latest locations of the group's other members, sent once the map is opened (design §8.3). */
    @EventListener
    void sendSnapshot(SessionSubscribeEvent event) {
        var groupId = StompGuard.groupIdOf(StompHeaderAccessor.wrap(event.getMessage()).getDestination());
        if (groupId == null || event.getUser() == null) {
            return;
        }
        var userId = event.getUser().getName();
        var snapshot = groupStore.members(groupId).stream()
                .filter(member -> member.location() != null && !member.userId().equals(userId))
                .map(member -> LocationUpdate.of(List.of(groupId), member.userId(), member.location()))
                .toList();
        messaging.convertAndSendToUser(userId, QUEUE, snapshot);
    }

    @EventListener
    void forget(SessionDisconnectEvent event) {
        if (event.getUser() != null) {
            throttles.remove(event.getUser().getName());
        }
    }

    /** {@code loc:{userId}}: lat, lng, accuracy, battery, ts (epoch s), read by {@code GroupStore.members}. */
    private void save(String userId, Member.Location location) {
        var fields = new LinkedHashMap<String, String>();
        fields.put("lat", Double.toString(location.lat()));
        fields.put("lng", Double.toString(location.lng()));
        if (location.accuracy() != null) {
            fields.put("accuracy", Double.toString(location.accuracy()));
        }
        if (location.battery() != null) {
            fields.put("battery", Integer.toString(location.battery()));
        }
        fields.put("ts", Long.toString(location.timestamp().getEpochSecond()));
        RedisWrites.hsetWithTtl(redis, "loc:" + userId, fields, LOCATION_TTL);
    }

    /** 5 decimals is about 1 m (design §9.3.3). */
    private static double round(double coordinate) {
        return Math.round(coordinate * 100_000) / 100_000.0;
    }
}
