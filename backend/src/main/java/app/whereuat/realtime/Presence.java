package app.whereuat.realtime;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@code presence:{userId}}: a hash with one field per replica the user is connected to, each field with its own
 * 60 s TTL (design §8.5). A user can briefly be on two replicas (a reconnect lands on B before A notices the dead
 * socket), so each replica only adds, renews and removes its own field. {@code member.online} goes out when the
 * hash goes from empty to non-empty, {@code member.offline} when removing a field empties it. A crashed replica's
 * field expires without an event; clients treat an old location {@code ts} as offline.
 */
@Component
@RequiredArgsConstructor
public class Presence {
    private static final Duration TTL = Duration.ofSeconds(60);
    private static final Duration REFRESH = Duration.ofSeconds(20);
    /** Adds this replica's field; returns 1 if the user wasn't online anywhere before. */
    private static final RedisScript<Long> ADD = RedisScript.of("""
            local existed = redis.call('EXISTS', KEYS[1])
            redis.call('HSET', KEYS[1], ARGV[1], '1')
            redis.call('HEXPIRE', KEYS[1], ARGV[2], 'FIELDS', 1, ARGV[1])
            return 1 - existed
            """, Long.class);
    /** Removes this replica's field; returns 1 if that took the user offline everywhere. */
    private static final RedisScript<Long> REMOVE = RedisScript.of("""
            if redis.call('HDEL', KEYS[1], ARGV[1]) == 0 then return 0 end
            return 1 - redis.call('EXISTS', KEYS[1])
            """, Long.class);

    private final StringRedisTemplate redis;
    private final MembershipCache membershipCache;
    private final GroupChannel groupChannel;
    private final RealtimeScheduler scheduler;
    private final String replicaId = UUID.randomUUID().toString();
    /** userId -> open session ids on this replica (ids, not a count: disconnect events can repeat). */
    private final Map<String, Set<String>> sessions = new ConcurrentHashMap<>();

    public static String key(String userId) {
        return "presence:" + userId;
    }

    @PostConstruct
    void start() {
        scheduler.every(REFRESH, this::refresh);
    }

    @EventListener
    void onConnected(SessionConnectedEvent event) {
        var sessionId = SimpMessageHeaderAccessor.getSessionId(event.getMessage().getHeaders());
        if (event.getUser() == null || sessionId == null) {
            return;
        }
        var userId = event.getUser().getName();
        var cameOnline = new AtomicBoolean();
        // The Redis call runs inside compute, so a user's connect and disconnect can't reach Redis out of order.
        sessions.compute(userId, (id, open) -> {
            var result = open == null ? new HashSet<String>() : open;
            var first = result.isEmpty();
            if (result.add(sessionId) && first) {
                cameOnline.set(Long.valueOf(1).equals(redis.execute(ADD, List.of(key(userId)), replicaId,
                        Long.toString(TTL.toSeconds()))));
            }
            return result;
        });
        if (cameOnline.get()) {
            announce(userId, "member.online");
        }
    }

    @EventListener
    void onDisconnect(SessionDisconnectEvent event) {
        if (event.getUser() == null) {
            return;
        }
        var userId = event.getUser().getName();
        var wentOffline = new AtomicBoolean();
        sessions.computeIfPresent(userId, (id, open) -> {
            if (!open.remove(event.getSessionId()) || !open.isEmpty()) {
                return open;
            }
            wentOffline.set(Long.valueOf(1).equals(redis.execute(REMOVE, List.of(key(userId)), replicaId)));
            return null;
        });
        if (wentOffline.get()) {
            announce(userId, "member.offline");
        }
    }

    private void announce(String userId, String type) {
        membershipCache.groupsOf(userId).forEach(groupId -> groupChannel.publishEvent(groupId, type, userId));
    }

    /** Renews this replica's fields in one pipeline. HEXPIRE never recreates a field that was removed meanwhile. */
    private void refresh() {
        var userIds = List.copyOf(sessions.keySet());
        if (userIds.isEmpty()) {
            return;
        }
        var field = replicaId.getBytes(StandardCharsets.UTF_8);
        redis.executePipelined((RedisCallback<Object>) connection -> {
            for (var userId : userIds) {
                connection.hashCommands().hExpire(key(userId).getBytes(StandardCharsets.UTF_8), TTL, field);
            }
            return null;
        });
    }
}
