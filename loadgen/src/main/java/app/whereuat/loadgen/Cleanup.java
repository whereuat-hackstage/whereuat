package app.whereuat.loadgen;

import io.lettuce.core.KeyScanCursor;
import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanCursor;

import java.util.List;

/**
 * Deletes every synthetic key (design §17.2). Patterns only match keys built from {@code synth-} ids or codes,
 * so real users' data is never touched. Uses {@code SCAN}, never {@code KEYS}, and runs on every cluster node.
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
            // Counters keyed by user id or by a synthetic email; a real "synth-..." email doesn't match.
            "ratelimit:*:" + Seeder.PREFIX + "0*",
            "ratelimit:*:" + Seeder.PREFIX + "*" + Seeder.EMAIL_DOMAIN);
    private static final int SCAN_COUNT = 1_000;

    private final RedisConnection redis;

    Cleanup(RedisConnection redis) {
        this.redis = redis;
    }

    /** Returns the number of keys deleted. */
    long run() {
        long deleted = 0;
        for (var pattern : PATTERNS) {
            var args = ScanArgs.Builder.matches(pattern).limit(SCAN_COUNT);
            ScanCursor cursor = ScanCursor.INITIAL;
            do {
                KeyScanCursor<String> page = redis.sync().scan(cursor, args);
                if (!page.getKeys().isEmpty()) {
                    // UNLINK frees memory in the background, so a big cleanup doesn't block Redis.
                    deleted += redis.sync().unlink(page.getKeys().toArray(String[]::new));
                }
                cursor = page;
            } while (!cursor.isFinished());
        }
        return deleted;
    }
}
