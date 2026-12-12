package app.whereuat.loadgen;

import java.util.Map;

/**
 * Settings from environment variables, so the same image runs locally and as a job in Azure.
 *
 * @param users        number of synthetic users to seed
 * @param randomSeed   seed for the group layout, so a run can be repeated exactly
 * @param passwordHash Argon2id hash shared by every synthetic user
 */
public record LoadgenConfig(
        String redisHost,
        int redisPort,
        String redisPassword,
        boolean redisSsl,
        boolean redisCluster,
        int users,
        long randomSeed,
        String passwordHash
) {
    /** Argon2id of {@code synthetic-load-test} with the backend's parameters (m=19 MiB, t=2, p=1). */
    static final String DEFAULT_PASSWORD_HASH =
            "$argon2id$v=19$m=19456,t=2,p=1$OJac+0L4LBcVkVcB/ZsFcQ$jeBme8v3d8lyYOCzKNjNw7Kj/ZL/IMaKArI3vhQVcew";

    /** Ids are {@code synth-NNNNNN}; a 7th digit would escape cleanup's rate-limit pattern. */
    static final int MAX_USERS = 999_999;

    public LoadgenConfig {
        if (users > MAX_USERS) {
            throw new IllegalArgumentException("SEED_USERS must be at most " + MAX_USERS);
        }
    }

    public static LoadgenConfig fromEnv(Map<String, String> env) {
        return new LoadgenConfig(
                env.getOrDefault("REDIS_HOST", "localhost"),
                Integer.parseInt(env.getOrDefault("REDIS_PORT", "6379")),
                env.getOrDefault("REDIS_PASSWORD", ""),
                Boolean.parseBoolean(env.getOrDefault("REDIS_SSL", "false")),
                Boolean.parseBoolean(env.getOrDefault("REDIS_CLUSTER", "false")),
                Integer.parseInt(env.getOrDefault("SEED_USERS", "100000")),
                Long.parseLong(env.getOrDefault("SEED_RANDOM_SEED", "42")),
                env.getOrDefault("SEED_PASSWORD_HASH", DEFAULT_PASSWORD_HASH));
    }
}
