package app.whereuat.location;

import app.whereuat.common.RedisWrites;
import app.whereuat.festival.FestivalStore;
import app.whereuat.group.GroupStore;
import app.whereuat.group.Member;
import app.whereuat.realtime.GroupChannel;
import app.whereuat.realtime.LocationCoalescer;
import app.whereuat.realtime.MembershipCache;
import app.whereuat.realtime.Presence;
import app.whereuat.realtime.StompGuard;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Location ingest, throttled persistence, publishing to watched groups and the map snapshot (design §8, §9.3). */
@Service
@RequiredArgsConstructor
public class LocationService {
    private static final Duration MIN_INTERVAL = Duration.ofSeconds(4);
    private static final Duration WRITE_INTERVAL = Duration.ofSeconds(15);
    public static final Duration LOCATION_TTL = Duration.ofDays(1);

    private final StringRedisTemplate redis;
    private final GroupStore groupStore;
    private final MembershipCache membershipCache;
    private final GroupChannel groupChannel;
    private final SimpMessagingTemplate messaging;
    private final Clock clock;
    private final MeterRegistry meters;
    private final FestivalStore festivalStore;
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
        // Through Redis even on one replica, so the multi-replica path is the only path (§8.2).
        groupChannel.publishLocation(membershipCache.groupsOf(userId), userId, location);
    }

    /**
     * Latest locations of the group's other members and whether they're online, sent once the map is opened
     * (design §8.3). Runs after {@code Watchers} has subscribed this replica to the group.
     */
    @EventListener
    @Order(1)
    void sendSnapshot(SessionSubscribeEvent event) {
        var groupId = StompGuard.groupIdOf(StompHeaderAccessor.wrap(event.getMessage()).getDestination());
        if (groupId == null || event.getUser() == null) {
            return;
        }
        var userId = event.getUser().getName();
        var located = groupStore.members(groupId).stream()
                .filter(member -> member.location() != null && !member.userId().equals(userId))
                .toList();
        var online = onlineFlags(located);
        var snapshot = new ArrayList<LocationUpdate>(located.size());
        for (int i = 0; i < located.size(); i++) {
            var member = located.get(i);
            snapshot.add(LocationUpdate.of(List.of(groupId), member.userId(), member.location())
                    .withOnline(Boolean.TRUE.equals(online.get(i))));
        }
        messaging.convertAndSendToUser(userId, LocationCoalescer.QUEUE, snapshot);
    }

    private List<Object> onlineFlags(List<Member> members) {
        if (members.isEmpty()) {
            return List.of();
        }
        return redis.executePipelined(new SessionCallback<Object>() {
            @Override
            @SuppressWarnings("unchecked")
            public Object execute(RedisOperations operations) {
                members.forEach(member -> operations.hasKey(Presence.key(member.userId())));
                return null;
            }
        });
    }

    @EventListener
    void forget(SessionDisconnectEvent event) {
        if (event.getUser() != null) {
            throttles.remove(event.getUser().getName());
        }
    }

    /**
     * {@code loc:{userId}}: lat, lng, accuracy, battery, ts (epoch s), read by {@code GroupStore.members}. The whole
     * hash is replaced, so the src/rssi of an earlier relayed position (design §8.8) don't stick. The festival
     * heatmap counts the same saved positions (design §8.7).
     */
    private void save(String userId, Member.Location location) {
        RedisWrites.replaceHashWithTtl(redis, key(userId), toHash(location), LOCATION_TTL);
        recordForHeatmap(userId, location);
    }

    /** Best-effort: the heatmap must never stop a location reaching the user's groups. */
    public void recordForHeatmap(String userId, Member.Location location) {
        try {
            festivalStore.record(userId, location);
        } catch (RuntimeException exception) {
            meters.counter("whereuat.festival.record.failed").increment();
        }
    }

    public static String key(String userId) {
        return "loc:" + userId;
    }

    /** The {@code loc:{userId}} fields of a location. */
    public static Map<String, String> toHash(Member.Location location) {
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
        if (location.source() != null) {
            fields.put("src", location.source());
        }
        return fields;
    }

    /** 5 decimals is about 1 m (design §9.3.3). */
    public static double round(double coordinate) {
        return Math.round(coordinate * 100_000) / 100_000.0;
    }
}
