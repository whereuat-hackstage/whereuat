package app.whereuat.loadgen;

import io.lettuce.core.LettuceFutures;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.ScoredValue;
import io.lettuce.core.SetArgs;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes synthetic users and groups straight to Redis in the backend's key layout (design §6.2, §11.4, §17.2):
 * <pre>
 * user:{userId}             HASH    username, email, passwordHash, status, locale, createdAt, emailVerifiedAt, synthetic
 * username:{username}       STRING  userId
 * email:{email}             STRING  userId
 * group:{groupId}           HASH    name, ownerId, joinCode, createdAt   (braces are a cluster hash tag)
 * group:{groupId}:members   ZSET    userId -> joinedAt (epoch ms)
 * user:{userId}:groups      SET     groupIds
 * joincode:{joinCode}       STRING  groupId
 * </pre>
 * Every id and join code starts with {@code synth-}, which is what {@link Cleanup} deletes by.
 */
final class Seeder {
    static final String PREFIX = "synth-";
    /** {@code .invalid} can never receive mail (RFC 2606), so synthetic users can't trigger real emails. */
    static final String EMAIL_DOMAIN = "@loadtest.invalid";
    private static final int BATCH = 5_000;
    private static final int JOIN_CODE_BYTES = 16;

    private final RedisConnection redis;
    private final LoadgenConfig config;
    private final SecureRandom random = new SecureRandom();
    private final List<RedisFuture<?>> inFlight = new ArrayList<>(BATCH);
    private final Map<String, RedisFuture<String>> indexWrites = new LinkedHashMap<>();

    Seeder(RedisConnection redis, LoadgenConfig config) {
        this.redis = redis;
        this.config = config;
    }

    record Result(int users, int groups, int memberships) {
    }

    Result seed() {
        // Re-seeding would leave the previous run's join codes behind; cleanup first keeps the data exact.
        if (redis.sync().exists(userKey(userId(0))) > 0) {
            throw new IllegalStateException("Synthetic data already exists; run cleanup first");
        }
        var plan = SeedPlan.generate(config.users(), config.randomSeed());
        var now = Instant.now();
        for (int user = 0; user < plan.userCount(); user++) {
            writeUser(user, now);
        }
        var groupsOfUser = new ArrayList<List<String>>(plan.userCount());
        for (int user = 0; user < plan.userCount(); user++) {
            groupsOfUser.add(new ArrayList<>(3));
        }
        // Membership (source of truth) is written before the user index, as in the backend (§6.3).
        for (int group = 0; group < plan.groups().size(); group++) {
            var members = plan.groups().get(group);
            writeGroup(groupId(group), members, now);
            for (int user : members) {
                groupsOfUser.get(user).add(groupId(group));
            }
        }
        for (int user = 0; user < plan.userCount(); user++) {
            send(redis.async().sadd(userKey(userId(user)) + ":groups", groupsOfUser.get(user).toArray(String[]::new)));
        }
        flush();
        return new Result(plan.userCount(), plan.groups().size(), plan.membershipCount());
    }

    static String userId(int user) {
        return PREFIX + "%06d".formatted(user + 1);
    }

    static String groupId(int group) {
        return PREFIX + "g-%06d".formatted(group + 1);
    }

    private void writeUser(int user, Instant now) {
        var id = userId(user);
        var email = id + EMAIL_DOMAIN;
        send(redis.async().hset(userKey(id), Map.of(
                "username", id,
                "email", email,
                "passwordHash", config.passwordHash(),
                "status", "ACTIVE",
                "locale", "en",
                "createdAt", now.toString(),
                "emailVerifiedAt", now.toString(),
                "synthetic", "true")));
        writeIndex("username:" + id, id);
        writeIndex("email:" + email, id);
    }

    private void writeGroup(String groupId, int[] members, Instant now) {
        var joinCode = newJoinCode();
        var key = "group:{" + groupId + "}";
        send(redis.async().hset(key, Map.of(
                "name", "Synthetic group " + groupId.substring(PREFIX.length()),
                "ownerId", userId(members[0]),
                "joinCode", joinCode,
                "createdAt", now.toString())));
        // Join times one millisecond apart, owner first, so "longest-standing member" is well defined.
        @SuppressWarnings("unchecked")
        ScoredValue<String>[] scored = new ScoredValue[members.length];
        for (int i = 0; i < members.length; i++) {
            scored[i] = ScoredValue.just(now.toEpochMilli() + i, userId(members[i]));
        }
        send(redis.async().zadd(key + ":members", scored));
        writeIndex("joincode:" + joinCode, groupId);
    }

    /** Random, so nobody can guess the code of a demo group that real users share with synthetic ones. */
    private String newJoinCode() {
        var bytes = new byte[JOIN_CODE_BYTES];
        random.nextBytes(bytes);
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** {@code SET NX}: never takes over an index key a real account already holds (checked in {@link #flush}). */
    private void writeIndex(String key, String value) {
        var future = redis.async().set(key, value, SetArgs.Builder.nx());
        indexWrites.put(key, future);
        send(future);
    }

    private void send(RedisFuture<?> future) {
        inFlight.add(future);
        if (inFlight.size() >= BATCH) {
            flush();
        }
    }

    /** Waits for the batch so the client never holds an unbounded number of pending replies. */
    private void flush() {
        if (!inFlight.isEmpty()
                && !LettuceFutures.awaitAll(Duration.ofSeconds(60), inFlight.toArray(RedisFuture[]::new))) {
            throw new IllegalStateException("Redis didn't answer a batch within 60 s");
        }
        inFlight.clear();
        indexWrites.forEach((key, write) -> {
            if (write.resultNow() == null) {
                throw new IllegalStateException(key + " already exists; check who owns it before running cleanup");
            }
        });
        indexWrites.clear();
    }

    private static String userKey(String userId) {
        return "user:" + userId;
    }
}
