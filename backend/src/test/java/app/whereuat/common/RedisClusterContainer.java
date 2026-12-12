package app.whereuat.common;

import org.testcontainers.containers.GenericContainer;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Redis 8 in cluster mode, one node holding all slots: it enforces the same CROSSSLOT rules as Azure Managed Redis
 * with the OSS cluster policy, and supports sharded pub/sub. Docker picks the host port; once started, the node is
 * told to announce that port, so the cluster client is redirected to an address the host can reach.
 */
public class RedisClusterContainer extends GenericContainer<RedisClusterContainer> {
    private static final int PORT = 6379;
    private static final Duration READY_TIMEOUT = Duration.ofSeconds(20);

    public RedisClusterContainer() {
        super("redis:8");
        withExposedPorts(PORT);
        // Single node and the bus port isn't published, so nothing else can join.
        withCommand("redis-server", "--cluster-enabled", "yes", "--cluster-announce-ip", "127.0.0.1",
                "--cluster-bus-port-protected-mode", "no", "--appendonly", "no");
    }

    @Override
    public void start() {
        super.start();
        try {
            cli("CONFIG", "SET", "cluster-announce-port", Integer.toString(getMappedPort(PORT)));
            assertThat(cli("CLUSTER", "ADDSLOTSRANGE", "0", "16383")).contains("OK");
            var deadline = System.nanoTime() + READY_TIMEOUT.toNanos();
            while (!cli("CLUSTER", "INFO").contains("cluster_state:ok")) {
                assertThat(System.nanoTime()).as("Redis cluster ready within %s", READY_TIMEOUT).isLessThan(deadline);
                Thread.sleep(100);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        } catch (java.io.IOException exception) {
            throw new IllegalStateException("Could not configure the Redis cluster", exception);
        }
    }

    /** {@code host:port} for {@code spring.data.redis.cluster.nodes}. */
    public String node() {
        return "127.0.0.1:" + getMappedPort(PORT);
    }

    private String cli(String... args) throws java.io.IOException, InterruptedException {
        var command = new String[args.length + 1];
        command[0] = "redis-cli";
        System.arraycopy(args, 0, command, 1, args.length);
        return execInContainer(command).getStdout();
    }
}
