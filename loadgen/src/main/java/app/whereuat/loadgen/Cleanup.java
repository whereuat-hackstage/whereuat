package app.whereuat.loadgen;

import io.lettuce.core.KeyScanCursor;
import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanCursor;
import io.lettuce.core.ScriptOutputType;

import java.util.List;
import java.util.function.Consumer;

/**
 * Deletes every synthetic key (design §17.2). Patterns only match keys built from {@code synth-} ids or codes,
 * so real users' data is never touched. Uses {@code SCAN}, never {@code KEYS}, and runs on every cluster node.
 * Memberships that cross between synthetic and real data are removed first (§17.5 scenario 6).
 */
final class Cleanup {
    static final List<String> PATTERNS = List.of(
            "user:" + Seeder.PREFIX + "*",              // user hash and user:{id}:groups
            "username:" + Seeder.PREFIX + "*",
            "email:" + Seeder.PREFIX + "*" + Seeder.EMAIL_DOMAIN,
            "group:{" + Seeder.PREFIX + "*",            // group hash and member set
            "joincode:" + Seeder.PREFIX + "*",
            "watch:{" + Seeder.PREFIX + "*",
            "verify:" + Seeder.PREFIX + "*",
            "reset:" + Seeder.PREFIX + "*",
            "loc:" + Seeder.PREFIX + "*",
            "presence:" + Seeder.PREFIX + "*",
            // Counters keyed by a synthetic user id (exactly 6 digits, so a real "synth-0...@" email doesn't match)
            // or by a synthetic email.
            "ratelimit:*:" + Seeder.PREFIX + "[0-9][0-9][0-9][0-9][0-9][0-9]",
            "ratelimit:*:" + Seeder.PREFIX + "*" + Seeder.EMAIL_DOMAIN);
    private static final String USER_GROUPS = "user:%s:groups";
    private static final String GROUP_MEMBERS = "group:{%s}:members";
    private static final int SCAN_COUNT = 1_000;
    /** Copy of the backend's RedisGroupStore.REMOVE_MEMBER: passes ownership on, or deletes an emptied group. */
    private static final String REMOVE_MEMBER = """
            if redis.call('ZREM', KEYS[2], ARGV[1]) == 0 then return {0} end
            if redis.call('ZCARD', KEYS[2]) == 0 then
              local code = redis.call('HGET', KEYS[1], 'joinCode')
              redis.call('DEL', KEYS[1], KEYS[2])
              return {2, code}
            end
            if redis.call('HGET', KEYS[1], 'ownerId') == ARGV[1] then
              local next = redis.call('ZRANGE', KEYS[2], 0, 0)[1]
              redis.call('HSET', KEYS[1], 'ownerId', next)
              return {3, next}
            end
            return {1}
            """;

    private final RedisConnection redis;

    Cleanup(RedisConnection redis) {
        this.redis = redis;
    }

    /** Returns the number of keys deleted. */
    long run() {
        detachFromRealData();
        long[] deleted = {0};
        // UNLINK frees memory in the background, so a big cleanup doesn't block Redis.
        PATTERNS.forEach(pattern -> scan(pattern, keys -> deleted[0] += redis.sync().unlink(keys)));
        return deleted[0];
    }

    /** Otherwise real groups keep phantom members (50-member cap) and real users phantom groups (10-group cap). */
    private void detachFromRealData() {
        scan(USER_GROUPS.formatted(Seeder.PREFIX + "*"), keys -> {
            for (var key : keys) {
                var userId = key.substring("user:".length(), key.length() - ":groups".length());
                for (var groupId : redis.sync().smembers(key)) {
                    if (!groupId.startsWith(Seeder.PREFIX)) {
                        leave(groupId, userId);
                    }
                }
            }
        });
        scan(GROUP_MEMBERS.formatted(Seeder.PREFIX + "*"), keys -> {
            for (var key : keys) {
                var groupId = key.substring("group:{".length(), key.indexOf('}'));
                for (var userId : redis.sync().zrange(key, 0, -1)) {
                    if (!userId.startsWith(Seeder.PREFIX)) {
                        redis.sync().srem(USER_GROUPS.formatted(userId), groupId);
                    }
                }
            }
        });
    }

    private void leave(String groupId, String userId) {
        List<Object> result = redis.sync().eval(REMOVE_MEMBER, ScriptOutputType.MULTI,
                new String[] {"group:{" + groupId + "}", GROUP_MEMBERS.formatted(groupId)}, userId);
        if (Long.valueOf(2).equals(result.getFirst()) && result.size() > 1 && result.get(1) != null) {
            redis.sync().del("joincode:" + result.get(1));
        }
    }

    private void scan(String pattern, Consumer<String[]> page) {
        var args = ScanArgs.Builder.matches(pattern).limit(SCAN_COUNT);
        ScanCursor cursor = ScanCursor.INITIAL;
        do {
            KeyScanCursor<String> result = redis.sync().scan(cursor, args);
            if (!result.getKeys().isEmpty()) {
                page.accept(result.getKeys().toArray(String[]::new));
            }
            cursor = result;
        } while (!cursor.isFinished());
    }
}
