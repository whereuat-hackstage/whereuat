package app.whereuat.realtime;

import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.api.StatefulConnection;
import io.lettuce.core.api.async.BaseRedisAsyncCommands;
import io.lettuce.core.cluster.RedisClusterClient;
import io.lettuce.core.codec.StringCodec;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * Redis pub/sub between replicas (design §8.2). One subscriber and one publisher connection per replica, both
 * from the same Lettuce client as the rest of the app; Lettuce re-subscribes after a reconnect. Delivery is
 * at-most-once: a lost location is replaced by the next one within 5 s.
 */
@Slf4j
@Component
public class Backplane {
    private final boolean sharded;
    private final MeterRegistry meters;
    private final StatefulRedisPubSubConnection<String, String> subscriber;
    private final StatefulConnection<String, String> publisherConnection;
    private final BaseRedisAsyncCommands<String, String> publisher;
    /** Handlers by channel prefix. */
    private final Map<String, BiConsumer<String, String>> handlers = new ConcurrentHashMap<>();

    Backplane(LettuceConnectionFactory factory, RealtimeProperties properties, MeterRegistry meters) {
        this.sharded = properties.shardedPubsub();
        this.meters = meters;
        switch (factory.getNativeClient()) {
            case RedisClusterClient cluster -> {
                var connection = cluster.connect(StringCodec.UTF8);
                var pubSub = cluster.connectPubSub(StringCodec.UTF8);
                // SSUBSCRIBE goes to the shard that owns the channel's slot; without propagation the messages
                // that shard delivers never reach the listener registered here.
                pubSub.setNodeMessagePropagation(true);
                this.subscriber = pubSub;
                this.publisherConnection = connection;
                this.publisher = connection.async();
            }
            case RedisClient client -> {
                var connection = client.connect(StringCodec.UTF8);
                this.subscriber = client.connectPubSub(StringCodec.UTF8);
                this.publisherConnection = connection;
                this.publisher = connection.async();
            }
            default -> throw new IllegalStateException("Unsupported Redis client: " + factory.getNativeClient());
        }
        subscriber.addListener(new RedisPubSubAdapter<>() {
            @Override
            public void message(String channel, String message) {
                dispatch(channel, message);
            }

            @Override
            public void smessage(String channel, String message) {
                dispatch(channel, message);
            }
        });
    }

    /** Routes messages on channels starting with {@code prefix} to {@code handler} (called on a Lettuce thread). */
    void onMessage(String prefix, BiConsumer<String, String> handler) {
        handlers.put(prefix, handler);
    }

    void publish(String channel, String message) {
        var future = sharded ? publisher.spublish(channel, message) : publisher.publish(channel, message);
        meters.counter("whereuat.backplane.published").increment();
        future.exceptionally(error -> {
            log.debug("Publish to {} failed: {}", channel, error.getMessage());
            return null;
        });
    }

    /** Commands go out in call order on one connection, so a subscribe and a later unsubscribe can't swap. */
    RedisFuture<Void> subscribe(String channel) {
        return sharded ? subscriber.async().ssubscribe(channel) : subscriber.async().subscribe(channel);
    }

    RedisFuture<Void> unsubscribe(String channel) {
        return sharded ? subscriber.async().sunsubscribe(channel) : subscriber.async().unsubscribe(channel);
    }

    private void dispatch(String channel, String message) {
        handlers.forEach((prefix, handler) -> {
            if (channel.startsWith(prefix)) {
                try {
                    handler.accept(channel, message);
                } catch (RuntimeException exception) {
                    log.warn("Failed to handle message on {}", channel, exception);
                }
            }
        });
    }

    @PreDestroy
    void close() {
        subscriber.close();
        publisherConnection.close();
    }
}
