package app.whereuat.realtime;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param shardedPubsub use {@code SPUBLISH}/{@code SSUBSCRIBE} (design §8.2.5). Needs the AMR OSS cluster policy;
 *                      with the Enterprise cluster policy keep it off and classic {@code PUBLISH}/{@code SUBSCRIBE}
 *                      is used.
 */
@ConfigurationProperties("whereuat.realtime")
public record RealtimeProperties(boolean shardedPubsub) {
}
