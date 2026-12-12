package app.whereuat.loadgen;

import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.StatefulConnection;
import io.lettuce.core.cluster.RedisClusterClient;
import io.lettuce.core.cluster.api.async.RedisClusterAsyncCommands;
import io.lettuce.core.cluster.api.sync.RedisClusterCommands;

/**
 * One Lettuce connection to a standalone Redis (local) or a cluster (Azure Managed Redis with the OSS cluster
 * policy). In cluster mode Lettuce routes each key to its node, runs {@code SCAN} on every node and splits
 * multi-key {@code UNLINK} by slot, so the seeder and cleanup code is the same for both.
 */
final class RedisConnection implements AutoCloseable {
    private final AutoCloseable client;
    private final StatefulConnection<String, String> connection;
    private final RedisClusterCommands<String, String> sync;
    private final RedisClusterAsyncCommands<String, String> async;

    private RedisConnection(AutoCloseable client, StatefulConnection<String, String> connection,
                            RedisClusterCommands<String, String> sync, RedisClusterAsyncCommands<String, String> async) {
        this.client = client;
        this.connection = connection;
        this.sync = sync;
        this.async = async;
    }

    static RedisConnection open(LoadgenConfig config) {
        var builder = RedisURI.builder()
                .withHost(config.redisHost())
                .withPort(config.redisPort())
                .withSsl(config.redisSsl());
        if (!config.redisPassword().isEmpty()) {
            builder.withAuthentication("default", config.redisPassword());
        }
        var uri = builder.build();
        if (config.redisCluster()) {
            var client = RedisClusterClient.create(uri);
            var connection = client.connect();
            return new RedisConnection(client::shutdown, connection, connection.sync(), connection.async());
        }
        var client = RedisClient.create(uri);
        var connection = client.connect();
        return new RedisConnection(client::shutdown, connection, connection.sync(), connection.async());
    }

    RedisClusterCommands<String, String> sync() {
        return sync;
    }

    /** Async commands are sent without waiting for replies, which pipelines them on the one connection. */
    RedisClusterAsyncCommands<String, String> async() {
        return async;
    }

    @Override
    public void close() throws Exception {
        connection.close();
        client.close();
    }
}
