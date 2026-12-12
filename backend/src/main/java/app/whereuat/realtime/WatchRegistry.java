package app.whereuat.realtime;

import io.lettuce.core.RedisFuture;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Which groups have a map open on any replica (design §8.2.2), so a location is published only for watched groups.
 *
 * <p>A replica announces {@code +} when its first local watcher of a group appears and {@code -} when the last one
 * leaves, and re-announces all its watched groups ({@code =}) every 10 s. Other replicas keep each announcement for
 * 30 s, so a crashed replica's groups age out and a new replica learns the full set right after it asks ({@code ?}).
 * "Is this group watched?" is then answered in memory, without a Redis round trip.
 */
@Component
@RequiredArgsConstructor
public class WatchRegistry {
    static final String CHANNEL = "watch.events";
    private static final Duration REFRESH = Duration.ofSeconds(10);
    private static final Duration REMOTE_TTL = Duration.ofSeconds(30);
    private static final Duration SUBSCRIBE_TIMEOUT = Duration.ofSeconds(5);
    private static final int GROUPS_PER_MESSAGE = 500;

    private final Backplane backplane;
    private final RealtimeScheduler scheduler;
    private final Clock clock;
    private final String replicaId = UUID.randomUUID().toString();
    private final Set<String> local = ConcurrentHashMap.newKeySet();
    /** groupId -> replicaId -> expiry (epoch ms) of its latest announcement. */
    private final Map<String, Map<String, Long>> remote = new ConcurrentHashMap<>();

    @PostConstruct
    void start() throws Exception {
        backplane.onMessage(CHANNEL, (channel, message) -> receive(message));
        backplane.subscribe(CHANNEL).get(SUBSCRIBE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        backplane.publish(CHANNEL, "?\t" + replicaId);
        scheduler.every(REFRESH, this::announceAll);
    }

    public boolean isWatched(String groupId) {
        if (local.contains(groupId)) {
            return true;
        }
        var replicas = remote.get(groupId);
        if (replicas == null) {
            return false;
        }
        var now = clock.millis();
        return replicas.values().stream().anyMatch(expiry -> expiry > now);
    }

    /** First local watcher of the group: listen to its channel. Completes once Redis confirms the subscription. */
    synchronized RedisFuture<Void> started(String groupId) {
        local.add(groupId);
        backplane.publish(CHANNEL, "+\t" + replicaId + "\t" + groupId);
        return backplane.subscribe(GroupChannel.of(groupId));
    }

    /** Last local watcher of the group left. */
    synchronized void stopped(String groupId) {
        local.remove(groupId);
        backplane.unsubscribe(GroupChannel.of(groupId));
        backplane.publish(CHANNEL, "-\t" + replicaId + "\t" + groupId);
    }

    /** Synchronized with started/stopped, so an old list can't be published after a newer stop. */
    synchronized void announceAll() {
        var groups = new ArrayList<>(local);
        for (int from = 0; from < groups.size(); from += GROUPS_PER_MESSAGE) {
            var chunk = groups.subList(from, Math.min(from + GROUPS_PER_MESSAGE, groups.size()));
            backplane.publish(CHANNEL, "=\t" + replicaId + "\t" + String.join(",", chunk));
        }
        var now = clock.millis();
        for (var groupId : new HashSet<>(remote.keySet())) {
            remote.computeIfPresent(groupId, (id, replicas) -> {
                replicas.values().removeIf(expiry -> expiry <= now);
                return replicas.isEmpty() ? null : replicas;
            });
        }
    }

    private void receive(String message) {
        var parts = message.split("\t", 3);
        if (parts.length < 2 || parts[1].equals(replicaId)) {
            return;
        }
        var replica = parts[1];
        switch (parts[0]) {
            case "?" -> announceAll();
            case "+", "=" -> {
                if (parts.length == 3 && !parts[2].isEmpty()) {
                    var expiry = clock.millis() + REMOTE_TTL.toMillis();
                    for (var groupId : parts[2].split(",")) {
                        // compute, not computeIfAbsent + put: the pruning in announceAll may drop an empty map.
                        remote.compute(groupId, (id, replicas) -> {
                            var result = replicas == null ? new ConcurrentHashMap<String, Long>() : replicas;
                            result.put(replica, expiry);
                            return result;
                        });
                    }
                }
            }
            case "-" -> {
                if (parts.length == 3) {
                    remote.computeIfPresent(parts[2], (id, replicas) -> {
                        replicas.remove(replica);
                        return replicas.isEmpty() ? null : replicas;
                    });
                }
            }
            default -> { }
        }
    }
}
