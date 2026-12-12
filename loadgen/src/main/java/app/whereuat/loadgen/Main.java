package app.whereuat.loadgen;

import java.time.Duration;

/** {@code java -jar loadgen.jar seed|cleanup}, configured with environment variables (see README). */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        var command = args.length == 1 ? args[0] : "";
        if (!command.equals("seed") && !command.equals("cleanup")) {
            System.err.println("Usage: loadgen seed|cleanup");
            System.exit(2);
        }
        var config = LoadgenConfig.fromEnv(System.getenv());
        long start = System.nanoTime();
        try (var redis = RedisConnection.open(config)) {
            if (command.equals("seed")) {
                var result = new Seeder(redis, config).seed();
                System.out.printf("Seeded %d users, %d groups, %d memberships in %s%n",
                        result.users(), result.groups(), result.memberships(), elapsed(start));
            } else {
                System.out.printf("Deleted %d synthetic keys in %s%n", new Cleanup(redis).run(), elapsed(start));
            }
        }
    }

    private static Duration elapsed(long start) {
        return Duration.ofNanos(System.nanoTime() - start).withNanos(0);
    }
}
