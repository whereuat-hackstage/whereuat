package app.whereuat.group;

import app.whereuat.common.ApiException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.connection.RedisClusterConnection;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Repairs drift between {@code group:{g}:members} (source of truth) and {@code user:{u}:groups} left by a join or
 * leave that failed between its two writes (design §6.3). One replica per run, elected with {@code lock:reconcile}.
 */
@Slf4j
@Component
@EnableScheduling
@RequiredArgsConstructor
class MembershipReconciler {
    private static final String MEMBERS_PREFIX = "group:{";
    private static final String MEMBERS_SUFFIX = "}:members";
    private static final String INDEX_PREFIX = "user:";
    private static final String INDEX_SUFFIX = ":groups";
    // Not released: it marks "ran recently", so only one replica runs per interval.
    private static final Duration LOCK_TTL = Duration.ofMinutes(9);

    private final StringRedisTemplate redis;
    private final GroupStore store;
    private final MembershipLock membershipLock;
    private final ApplicationEventPublisher events;

    @Scheduled(initialDelay = 10, fixedDelay = 10, timeUnit = TimeUnit.MINUTES)
    void scheduledRun() {
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent("lock:reconcile", "1", LOCK_TTL))) {
            return;
        }
        // Off the shared scheduler: it also sends the STOMP heartbeats, which a long run would stall.
        Thread.ofVirtual().name("membership-reconciler").start(() -> {
            try {
                var repaired = run();
                if (repaired > 0) {
                    log.warn("Membership reconciliation repaired {} entries", repaired);
                }
            } catch (RuntimeException exception) {
                log.warn("Membership reconciliation failed", exception);
            }
        });
    }

    /** One full pass; returns the number of repaired index entries. */
    // ponytail: full scan per run (~150k keys at 100k users); resume from a saved cursor if a run outlasts LOCK_TTL.
    int run() {
        var repaired = 0;
        for (var key : keys(MEMBERS_PREFIX + "*" + MEMBERS_SUFFIX)) {
            var groupId = key.substring(MEMBERS_PREFIX.length(), key.length() - MEMBERS_SUFFIX.length());
            var members = redis.opsForZSet().range(key, 0, -1);
            for (var userId : members == null ? List.<String>of() : members) {
                if (!store.userGroupIds(userId).contains(groupId)) {
                    repaired += repair(groupId, userId, () -> store.isMember(groupId, userId)
                            && !store.userGroupIds(userId).contains(groupId)
                            && store.reserveIndexSlot(userId, groupId, Integer.MAX_VALUE) == GroupStore.Reservation.ADDED);
                }
            }
        }
        for (var key : keys(INDEX_PREFIX + "*" + INDEX_SUFFIX)) {
            var userId = key.substring(INDEX_PREFIX.length(), key.length() - INDEX_SUFFIX.length());
            for (var groupId : store.userGroupIds(userId)) {
                if (!store.isMember(groupId, userId)) {
                    repaired += repair(groupId, userId, () -> {
                        if (store.isMember(groupId, userId)) {
                            return false;
                        }
                        store.removeFromIndex(userId, groupId);
                        return true;
                    });
                }
            }
        }
        return repaired;
    }

    /** Re-checks under the user's membership lock, so an in-flight join or leave isn't "repaired" mid-way. */
    private int repair(String groupId, String userId, Supplier<Boolean> fix) {
        try {
            if (!membershipLock.withLock(userId, fix)) {
                return 0;
            }
        } catch (ApiException busy) {
            return 0; // lock still held after MembershipLock's 3 s wait; the next run retries
        }
        log.info("Repaired group index of user {} for group {}", userId, groupId);
        events.publishEvent(new GroupEvent(GroupEvent.Type.INDEX_REPAIRED, groupId, userId));
        return 1;
    }

    /** SCAN on every primary: in cluster mode each node only scans its own slots. */
    private List<String> keys(String pattern) {
        var options = ScanOptions.scanOptions().match(pattern).count(1000).build();
        return redis.execute((RedisCallback<List<String>>) connection -> {
            var keys = new ArrayList<String>();
            if (connection instanceof RedisClusterConnection cluster) {
                for (var node : cluster.clusterGetNodes()) {
                    if (node.isMaster()) {
                        collect(cluster.scan(node, options), keys);
                    }
                }
            } else {
                collect(connection.keyCommands().scan(options), keys);
            }
            return keys;
        });
    }

    private static void collect(Cursor<byte[]> cursor, List<String> keys) {
        try (cursor) {
            cursor.forEachRemaining(key -> keys.add(new String(key, StandardCharsets.UTF_8)));
        }
    }
}
