package app.whereuat.realtime;

import io.lettuce.core.RedisFuture;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;
import org.springframework.web.socket.messaging.SessionUnsubscribeEvent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Who has which group's map open on this replica: subscribing to {@code /topic/group.{id}} means watching (§8.1).
 * The first local watcher of a group subscribes this replica to the group's Redis channel and the last one
 * unsubscribes it (§8.2.3).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class Watchers {
    private static final long SUBSCRIBE_TIMEOUT_MS = 5_000;

    private final WatchRegistry registry;
    // One lock per replica; shard it if fan-out shows up in profiles.
    private final Map<String, Map<String, String>> watchersByGroup = new HashMap<>(); // groupId -> sessionId -> userId
    private final Map<String, Map<String, String>> groupsBySession = new HashMap<>(); // sessionId -> subscriptionId -> groupId

    /** Users on this replica watching the group. */
    public synchronized Set<String> watchingUsers(String groupId) {
        return new HashSet<>(watchersByGroup.getOrDefault(groupId, Map.of()).values());
    }

    /** Runs before the snapshot is sent, so updates published after the snapshot already reach this replica. */
    @EventListener
    @Order(0)
    void onSubscribe(SessionSubscribeEvent event) {
        var accessor = StompHeaderAccessor.wrap(event.getMessage());
        var groupId = StompGuard.groupIdOf(accessor.getDestination());
        if (groupId == null || event.getUser() == null) {
            return;
        }
        var subscribed = add(accessor.getSessionId(), accessor.getSubscriptionId(), event.getUser().getName(), groupId);
        if (subscribed != null) {
            try {
                subscribed.get(SUBSCRIBE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (Exception exception) {
                // Lettuce keeps the subscription and re-sends it on reconnect; live updates start once it's active.
                log.warn("Subscribing to group {} is taking longer than expected", groupId, exception);
            }
        }
    }

    @EventListener
    void onUnsubscribe(SessionUnsubscribeEvent event) {
        var accessor = StompHeaderAccessor.wrap(event.getMessage());
        remove(accessor.getSessionId(), accessor.getSubscriptionId());
    }

    @EventListener
    void onDisconnect(SessionDisconnectEvent event) {
        removeSession(event.getSessionId());
    }

    /** Returns the Redis subscription if this is the group's first local watcher, else {@code null}. */
    synchronized RedisFuture<Void> add(String sessionId, String subscriptionId, String userId, String groupId) {
        groupsBySession.computeIfAbsent(sessionId, id -> new HashMap<>()).put(subscriptionId, groupId);
        var sessions = watchersByGroup.computeIfAbsent(groupId, id -> new HashMap<>());
        var first = sessions.isEmpty();
        sessions.put(sessionId, userId);
        return first ? registry.started(groupId) : null;
    }

    synchronized void remove(String sessionId, String subscriptionId) {
        var subscriptions = groupsBySession.get(sessionId);
        if (subscriptions == null) {
            return;
        }
        var groupId = subscriptions.remove(subscriptionId);
        if (subscriptions.isEmpty()) {
            groupsBySession.remove(sessionId);
        }
        if (groupId != null && !subscriptions.containsValue(groupId)) {
            unwatch(groupId, sessionId);
        }
    }

    /** A subscription that {@link #revoke} took away. */
    record Revoked(String sessionId, String subscriptionId, String userId) {
    }

    /**
     * Stops {@code userId} (or, if {@code null}, everyone) from watching the group on this replica and returns the
     * subscriptions that were removed, so the broker can drop them too (#23).
     */
    synchronized java.util.List<Revoked> revoke(String groupId, String userId) {
        var revoked = new java.util.ArrayList<Revoked>();
        var sessions = watchersByGroup.get(groupId);
        if (sessions == null) {
            return revoked;
        }
        for (var entry : new HashMap<>(sessions).entrySet()) {
            if (userId != null && !userId.equals(entry.getValue())) {
                continue;
            }
            var subscriptions = groupsBySession.get(entry.getKey());
            if (subscriptions != null) {
                for (var subscription : new HashMap<>(subscriptions).entrySet()) {
                    if (subscription.getValue().equals(groupId)) {
                        revoked.add(new Revoked(entry.getKey(), subscription.getKey(), entry.getValue()));
                        remove(entry.getKey(), subscription.getKey());
                    }
                }
            }
        }
        return revoked;
    }

    synchronized void removeSession(String sessionId) {
        var subscriptions = groupsBySession.remove(sessionId);
        if (subscriptions != null) {
            new HashSet<>(subscriptions.values()).forEach(groupId -> unwatch(groupId, sessionId));
        }
    }

    private void unwatch(String groupId, String sessionId) {
        var sessions = watchersByGroup.get(groupId);
        if (sessions != null && sessions.remove(sessionId) != null && sessions.isEmpty()) {
            watchersByGroup.remove(groupId);
            registry.stopped(groupId);
        }
    }
}
