package app.whereuat.group;

import app.whereuat.common.RedisClusterContainer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** Corrupts the group index both ways and checks one run repairs it, on Redis in cluster mode as on Azure. */
@Testcontainers
@SpringBootTest(properties = {
        "whereuat.auth.code-secret=test-secret",
        "whereuat.auth.jwt.allow-ephemeral-key=true",
        "whereuat.email.mode=log"
})
class MembershipReconcilerIntegrationTest {

    @Container
    static final RedisClusterContainer REDIS = new RedisClusterContainer();

    @DynamicPropertySource
    static void clusterNodes(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.cluster.nodes", REDIS::node);
        registry.add("whereuat.redis.cluster-announced-host", () -> "localhost");
    }

    @Autowired
    MembershipReconciler reconciler;

    @Autowired
    GroupStore store;

    @Autowired
    StringRedisTemplate redis;

    @BeforeEach
    void emptyRedis() {
        redis.execute((org.springframework.data.redis.core.RedisCallback<Void>) connection -> {
            connection.serverCommands().flushAll();
            return null;
        });
    }

    @Test
    void oneRunRepairsMissingAndStaleIndexEntries() {
        store.create(new Group("g1", "Festival", "owner", "code-g1-0000000000", Instant.now(), 1));
        // Consistent member: left alone.
        store.reserveIndexSlot("member", "g1", 10);
        store.addMember("g1", "code-g1-0000000000", "member", Instant.now(), 50);
        // Member without index entry: the owner (create doesn't index). Index entries without membership:
        // a group the user isn't in, and a group that no longer exists.
        store.reserveIndexSlot("member", "gone", 10);
        store.reserveIndexSlot("stranger", "g1", 10);

        assertThat(reconciler.run()).isEqualTo(3);

        assertThat(index("owner")).containsExactly("g1");
        assertThat(index("member")).containsExactly("g1");
        assertThat(index("stranger")).isEmpty();
        assertThat(reconciler.run()).isZero();
    }

    @Test
    void anInFlightJoinIsNotRepaired() {
        store.reserveIndexSlot("joining", "g2", 10);
        // Another replica holds the user's lock mid-join: index reserved, member not yet added.
        redis.opsForValue().set("lock:membership:joining", "another-replica", java.time.Duration.ofSeconds(10));

        assertThat(reconciler.run()).isZero();
        assertThat(index("joining")).containsExactly("g2");
    }

    private java.util.Set<String> index(String userId) {
        return redis.opsForSet().members("user:" + userId + ":groups");
    }
}
