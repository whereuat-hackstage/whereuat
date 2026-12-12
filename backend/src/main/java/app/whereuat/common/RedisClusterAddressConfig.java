package app.whereuat.common;

import io.lettuce.core.internal.HostAndPort;
import io.lettuce.core.resource.DnsResolvers;
import io.lettuce.core.resource.MappingSocketAddressResolver;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.data.redis.autoconfigure.ClientResourcesBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Azure Managed Redis with the OSS cluster policy advertises its shards by IP address (e.g. {@code 10.0.0.4:8501}),
 * but its TLS certificate only names the cache's host name, so the handshake to a shard fails. Every advertised
 * address is mapped to the cache host name with the shard's port; the host name routes by port, and TLS verifies
 * against it. Unresolved on purpose: the TLS handshake then uses the host name.
 */
@Configuration
// Not @ConditionalOnProperty: that matches the empty default too, which would break every non-AMR connection.
@ConditionalOnExpression("!'${whereuat.redis.cluster-announced-host:}'.isBlank()")
class RedisClusterAddressConfig {

    @Bean
    ClientResourcesBuilderCustomizer clusterAnnouncedHost(@Value("${whereuat.redis.cluster-announced-host}") String host) {
        return builder -> builder.socketAddressResolver(MappingSocketAddressResolver.create(DnsResolvers.UNRESOLVED,
                address -> HostAndPort.of(host, address.getPort())));
    }
}
