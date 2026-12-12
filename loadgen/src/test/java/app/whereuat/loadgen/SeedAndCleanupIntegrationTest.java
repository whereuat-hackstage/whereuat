package app.whereuat.loadgen;

import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanCursor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Seeds a real Redis and checks the data against the backend's key layout and invariants (§6.2, §6.3). */
@Testcontainers
class SeedAndCleanupIntegrationTest {
    private static final int USERS = 500;

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8").withExposedPorts(6379);

    private LoadgenConfig config;
    private RedisConnection redis;

    @BeforeEach
    void connect() {
        config = new LoadgenConfig(REDIS.getHost(), REDIS.getMappedPort(6379), "", false, false, USERS, 42,
                LoadgenConfig.DEFAULT_PASSWORD_HASH);
        redis = RedisConnection.open(config);
        redis.sync().flushall();
    }

    @AfterEach
    void close() throws Exception {
        redis.close();
    }

    @Test
    void seedsActiveSyntheticUsersWithTheirIndexKeys() {
        var result = new Seeder(redis, config).seed();

        assertThat(result.users()).isEqualTo(USERS);
        var user = redis.sync().hgetall("user:synth-000001");
        assertThat(user)
                .containsEntry("username", "synth-000001")
                .containsEntry("email", "synth-000001@loadtest.invalid")
                .containsEntry("status", "ACTIVE")
                .containsEntry("synthetic", "true")
                .containsEntry("passwordHash", LoadgenConfig.DEFAULT_PASSWORD_HASH)
                .containsKeys("locale", "createdAt", "emailVerifiedAt");
        assertThat(redis.sync().get("username:synth-000001")).isEqualTo("synth-000001");
        assertThat(redis.sync().get("email:synth-000001@loadtest.invalid")).isEqualTo("synth-000001");
        assertThat(redis.sync().exists("user:synth-000500")).isEqualTo(1);
        assertThat(redis.sync().exists("user:synth-000501")).isZero();
    }

    @Test
    void groupsFollowTheBackendLayoutAndInvariants() {
        var result = new Seeder(redis, config).seed();

        var indexed = new HashMap<String, Set<String>>();
        for (int user = 0; user < USERS; user++) {
            var userId = Seeder.userId(user);
            var groups = redis.sync().smembers("user:" + userId + ":groups");
            assertThat(groups).as("groups of " + userId).hasSizeBetween(1, SeedPlan.MAX_GROUPS_PER_USER);
            indexed.put(userId, groups);
        }
        int memberships = 0;
        for (int group = 0; group < result.groups(); group++) {
            var groupId = Seeder.groupId(group);
            var hash = redis.sync().hgetall("group:{" + groupId + "}");
            assertThat(hash).containsKeys("name", "ownerId", "joinCode", "createdAt");
            assertThat(redis.sync().get("joincode:" + hash.get("joinCode"))).isEqualTo(groupId);
            assertThat(hash.get("joinCode")).startsWith(Seeder.PREFIX).hasSizeGreaterThanOrEqualTo(16);

            var members = redis.sync().zrange("group:{" + groupId + "}:members", 0, -1);
            assertThat(members).hasSizeBetween(SeedPlan.MIN_GROUP_SIZE, SeedPlan.MAX_GROUP_SIZE);
            assertThat(members.getFirst()).as("owner joined first").isEqualTo(hash.get("ownerId"));
            for (var member : members) {
                assertThat(indexed.get(member)).as("index of " + member).contains(groupId);
            }
            memberships += members.size();
        }
        int indexEntries = indexed.values().stream().mapToInt(Set::size).sum();
        assertThat(indexEntries).as("no index entry without a membership").isEqualTo(memberships);
        assertThat(memberships).isEqualTo(result.memberships());
    }

    @Test
    void refusesToSeedTwice() {
        new Seeder(redis, config).seed();

        assertThatThrownBy(() -> new Seeder(redis, config).seed())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cleanup");
    }

    @Test
    void cleanupRemovesEverySyntheticKeyAndNothingElse() {
        new Seeder(redis, config).seed();
        // Keys the backend writes later during a test run.
        redis.sync().hset("loc:synth-000001", Map.of("lat", "44.4", "lng", "26.1"));
        redis.sync().set("presence:synth-000001", "replica-1");
        redis.sync().set("ratelimit:group-join:synth-000001", "1");
        redis.sync().set("ratelimit:login:synth-000001@loadtest.invalid", "1");
        redis.sync().set("verify:synth-000002", "code");
        // Real data, including an email that happens to start with "synth-".
        var realKeys = List.of("user:3f2a", "email:synth-fan@gmail.com", "ratelimit:login:synth-fan@gmail.com",
                "username:alice", "group:{3f2a}", "joincode:abcdefghijklmnop");
        realKeys.forEach(key -> redis.sync().set(key, "real"));

        var deleted = new Cleanup(redis).run();

        assertThat(deleted).isGreaterThan(USERS * 4L);
        assertThat(scan("*synth-*"))
                .containsExactlyInAnyOrder("email:synth-fan@gmail.com", "ratelimit:login:synth-fan@gmail.com");
        assertThat(redis.sync().exists(realKeys.toArray(String[]::new))).isEqualTo(realKeys.size());
    }

    @Test
    void cleanupRemovesMembershipsBetweenSyntheticAndRealData() {
        new Seeder(redis, config).seed();
        var synthGroup = Seeder.groupId(0);
        var synthUser = Seeder.userId(0);
        // A real user in a synthetic group, and a synthetic user in a real group.
        redis.sync().zadd("group:{" + synthGroup + "}:members", 1, "3f2a");
        redis.sync().zadd("group:{8c1e}:members", 1, "3f2a");
        redis.sync().zadd("group:{8c1e}:members", 2, synthUser);
        redis.sync().sadd("user:3f2a:groups", synthGroup, "8c1e");
        redis.sync().sadd("user:" + synthUser + ":groups", "8c1e");

        new Cleanup(redis).run();

        assertThat(redis.sync().zrange("group:{8c1e}:members", 0, -1)).containsExactly("3f2a");
        assertThat(redis.sync().smembers("user:3f2a:groups")).containsExactly("8c1e");
    }

    @Test
    void cleanupLeavesRealGroupsTheWayTheBackendWould() {
        new Seeder(redis, config).seed();
        var owner = Seeder.userId(0);
        // Real group owned by a synthetic user, with one real member: ownership passes to the real member.
        redis.sync().hset("group:{8c1e}", Map.of("ownerId", owner, "joinCode", "code8c1e"));
        redis.sync().zadd("group:{8c1e}:members", 1, owner);
        redis.sync().zadd("group:{8c1e}:members", 2, "3f2a");
        redis.sync().sadd("user:" + owner + ":groups", "8c1e");
        // Real group with only synthetic members: deleted with its join code.
        redis.sync().hset("group:{9d2f}", Map.of("ownerId", owner, "joinCode", "code9d2f"));
        redis.sync().zadd("group:{9d2f}:members", 1, owner);
        redis.sync().set("joincode:code9d2f", "9d2f");
        redis.sync().sadd("user:" + owner + ":groups", "9d2f");

        new Cleanup(redis).run();

        assertThat(redis.sync().hget("group:{8c1e}", "ownerId")).isEqualTo("3f2a");
        assertThat(redis.sync().exists("group:{9d2f}", "group:{9d2f}:members", "joincode:code9d2f")).isZero();
    }

    @Test
    void refusesToTakeOverAnIndexKeyARealAccountHolds() {
        redis.sync().set("email:synth-000007@loadtest.invalid", "3f2a");

        assertThatThrownBy(() -> new Seeder(redis, config).seed())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("email:synth-000007@loadtest.invalid");
        assertThat(redis.sync().get("email:synth-000007@loadtest.invalid")).isEqualTo("3f2a");
    }

    private List<String> scan(String pattern) {
        var keys = new ArrayList<String>();
        ScanCursor cursor = ScanCursor.INITIAL;
        do {
            var page = redis.sync().scan(cursor, ScanArgs.Builder.matches(pattern).limit(1_000));
            keys.addAll(page.getKeys());
            cursor = page;
        } while (!cursor.isFinished());
        return new ArrayList<>(new HashSet<>(keys));
    }
}
