package app.whereuat.loadgen;

import java.net.URI;
import java.time.Duration;
import java.util.Map;

/**
 * Simulator settings from environment variables (see README). One instance simulates the seeded users
 * {@code [firstUser, firstUser + users)}; run several instances with different ranges for more load.
 *
 * @param bbox minLat, minLng, maxLat, maxLng of the area users move in
 */
record SimulatorConfig(
        URI apiUrl,
        String loadtestSecret,
        int firstUser,
        int users,
        Duration duration,
        int connectsPerSecond,
        double watcherShare,
        double membershipChurnPerSecond,
        double reconnectSharePerMinute,
        double[] bbox
) {
    /** Bucharest city centre. */
    static final String DEFAULT_BBOX = "44.38,26.02,44.48,26.18";

    static SimulatorConfig fromEnv(Map<String, String> env, LoadgenConfig seed) {
        var secret = env.getOrDefault("LOADTEST_SECRET", "");
        if (secret.isEmpty()) {
            throw new IllegalArgumentException("LOADTEST_SECRET is required (the backend's /internal/test/tokens secret)");
        }
        int firstUser = Integer.parseInt(env.getOrDefault("SIM_FIRST_USER", "0"));
        int users = Integer.parseInt(env.getOrDefault("SIM_USERS", Integer.toString(seed.users() - firstUser)));
        if (firstUser < 0 || users < 1 || firstUser + users > seed.users()) {
            throw new IllegalArgumentException("SIM_FIRST_USER + SIM_USERS must be within SEED_USERS=" + seed.users());
        }
        var bbox = new double[4];
        var parts = env.getOrDefault("SIM_BBOX", DEFAULT_BBOX).split(",");
        for (int i = 0; i < 4; i++) {
            bbox[i] = Double.parseDouble(parts[i].trim());
        }
        return new SimulatorConfig(
                URI.create(env.getOrDefault("SIM_API_URL", "http://localhost:8080")),
                secret,
                firstUser,
                users,
                Duration.ofMinutes(Long.parseLong(env.getOrDefault("SIM_MINUTES", "10"))),
                Integer.parseInt(env.getOrDefault("SIM_CONNECTS_PER_SECOND", "500")),
                Double.parseDouble(env.getOrDefault("SIM_WATCHER_SHARE", "0.10")),
                Double.parseDouble(env.getOrDefault("SIM_MEMBERSHIP_CHURN_PER_SECOND", "1")),
                Double.parseDouble(env.getOrDefault("SIM_RECONNECT_SHARE_PER_MINUTE", "0.01")),
                bbox);
    }
}
