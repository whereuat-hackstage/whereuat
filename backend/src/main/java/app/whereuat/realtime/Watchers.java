package app.whereuat.realtime;

import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;
import org.springframework.web.socket.messaging.SessionUnsubscribeEvent;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Who has which group's map open on this replica: subscribing to {@code /topic/group.{id}} means watching (§8.1). */
@Component
public class Watchers {
    // ponytail: one lock per replica; shard it if fan-out shows up in profiles.
    private final Map<String, Map<String, String>> watchersByGroup = new HashMap<>(); // groupId -> sessionId -> userId
    private final Map<String, Map<String, String>> groupsBySession = new HashMap<>(); // sessionId -> subscriptionId -> groupId

    /** Watching users per user id, with the groups (among {@code groupIds}) each of them watches. */
    public synchronized Map<String, Set<String>> watchersOf(Collection<String> groupIds) {
        var result = new HashMap<String, Set<String>>();
        for (var groupId : groupIds) {
            for (var userId : watchersByGroup.getOrDefault(groupId, Map.of()).values()) {
                result.computeIfAbsent(userId, id -> new LinkedHashSet<>()).add(groupId);
            }
        }
        return result;
    }

    @EventListener
    void onSubscribe(SessionSubscribeEvent event) {
        var accessor = StompHeaderAccessor.wrap(event.getMessage());
        var groupId = StompGuard.groupIdOf(accessor.getDestination());
        if (groupId != null && event.getUser() != null) {
            add(accessor.getSessionId(), accessor.getSubscriptionId(), event.getUser().getName(), groupId);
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

    synchronized void add(String sessionId, String subscriptionId, String userId, String groupId) {
        groupsBySession.computeIfAbsent(sessionId, id -> new HashMap<>()).put(subscriptionId, groupId);
        watchersByGroup.computeIfAbsent(groupId, id -> new HashMap<>()).put(sessionId, userId);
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

    synchronized void removeSession(String sessionId) {
        var subscriptions = groupsBySession.remove(sessionId);
        if (subscriptions != null) {
            subscriptions.values().forEach(groupId -> unwatch(groupId, sessionId));
        }
    }

    private void unwatch(String groupId, String sessionId) {
        var sessions = watchersByGroup.get(groupId);
        if (sessions != null) {
            sessions.remove(sessionId);
            if (sessions.isEmpty()) {
                watchersByGroup.remove(groupId);
            }
        }
    }
}
