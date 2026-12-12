package app.whereuat.realtime;

import app.whereuat.group.GroupStore;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Per-replica cache of {@code user:{userId}:groups} for the hot paths: every accepted location and every map
 * subscription (design §8.4). Entries live 60 s and are evicted on every replica when a membership changes.
 */
@Component
@RequiredArgsConstructor
public class MembershipCache {
    static final String CHANNEL = "membership.invalidate";
    private static final Duration TTL = Duration.ofSeconds(60);

    private final GroupStore store;
    private final Backplane backplane;
    private final RealtimeScheduler scheduler;
    private final Clock clock;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    /** Bumped by every eviction, so a load that overlapped one isn't kept. */
    private final AtomicLong evictions = new AtomicLong();

    private record Entry(Set<String> groupIds, long expiresAt) {
    }

    @PostConstruct
    void start() throws Exception {
        backplane.onMessage(CHANNEL, (channel, userId) -> evict(userId));
        backplane.subscribe(CHANNEL).get(5, TimeUnit.SECONDS);
        scheduler.every(TTL, () -> entries.values().removeIf(entry -> entry.expiresAt() <= clock.millis()));
    }

    public Set<String> groupsOf(String userId) {
        var cached = entries.get(userId);
        if (cached != null && cached.expiresAt() > clock.millis()) {
            return cached.groupIds();
        }
        var before = evictions.get();
        var entry = new Entry(Set.copyOf(store.userGroupIds(userId)), clock.millis() + TTL.toMillis());
        entries.put(userId, entry);
        if (evictions.get() != before) {
            // An eviction ran while loading: the value may predate the change, so don't keep it.
            entries.remove(userId, entry);
        }
        return entry.groupIds();
    }

    public boolean isMember(String userId, String groupId) {
        return groupsOf(userId).contains(groupId);
    }

    /** Evicts here at once (read-your-writes on this replica) and on the other replicas via Redis. */
    void invalidate(String userId) {
        evict(userId);
        backplane.publish(CHANNEL, userId);
    }

    private void evict(String userId) {
        evictions.incrementAndGet();
        entries.remove(userId);
    }
}
