package app.whereuat.loadgen;

import java.time.Duration;

/** {@code java -jar loadgen.jar seed|cleanup|simulate}, configured with environment variables (see README). */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        var command = args.length == 1 ? args[0] : "";
        if (!command.equals("seed") && !command.equals("cleanup") && !command.equals("simulate")) {
            System.err.println("Usage: loadgen seed|cleanup|simulate");
            System.exit(2);
        }
        var config = LoadgenConfig.fromEnv(System.getenv());
        if (command.equals("simulate")) {
            // The JDK's 16 KB defaults per socket are most of a connection's memory; frames here are < 2 KB.
            for (var property : new String[] {"jdk.httpclient.bufsize", "jdk.httpclient.websocket.writeBufferSize",
                    "jdk.httpclient.websocket.intermediateBufferSize"}) {
                if (System.getProperty(property) == null) {
                    System.setProperty(property, "2048");
                }
            }
            // Exit code 1 when the client-side targets of design §17.6 are missed, so a job run shows it.
            System.exit(new Simulator(SimulatorConfig.fromEnv(System.getenv(), config), config).run() ? 0 : 1);
        }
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
