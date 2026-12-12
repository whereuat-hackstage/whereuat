package app.whereuat.common;

import io.lettuce.authx.TokenBasedRedisCredentialsProvider;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisCredentialsProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientOptionsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConfiguration;
import org.springframework.data.redis.connection.lettuce.RedisCredentialsProviderFactory;
import redis.clients.authentication.entraid.EntraIDTokenAuthConfigBuilder;
import redis.clients.authentication.entraid.ManagedIdentityInfo.UserManagedIdentityType;

import java.util.Set;

/**
 * Azure Managed Redis with Entra ID instead of access keys (design §11.5): the backend's user-assigned managed
 * identity gets a token for Redis, and Lettuce renews it before it expires and re-authenticates open connections
 * (including pub/sub) with {@code AUTH}. Locally and in tests {@code whereuat.redis.auth=password} keeps the plain
 * connection.
 */
@Configuration
@ConditionalOnProperty(name = "whereuat.redis.auth", havingValue = "entra")
class EntraRedisAuthConfig {
    /**
     * For a managed identity the library passes this to MSAL as the <em>resource</em>, so it must not carry the
     * {@code /.default} suffix of an OAuth scope (the token endpoint rejects it).
     */
    private static final Set<String> REDIS_RESOURCE = Set.of("https://redis.azure.com");

    /** Closed on shutdown, which stops its token renewal. */
    @Bean(destroyMethod = "close")
    TokenBasedRedisCredentialsProvider redisCredentialsProvider(@Value("${AZURE_CLIENT_ID}") String clientId) {
        return TokenBasedRedisCredentialsProvider.create(EntraIDTokenAuthConfigBuilder.builder()
                .userAssignedManagedIdentity(UserManagedIdentityType.CLIENT_ID, clientId)
                .scopes(REDIS_RESOURCE)
                .build());
    }

    @Bean
    LettuceClientConfigurationBuilderCustomizer entraRedisCredentials(TokenBasedRedisCredentialsProvider provider) {
        return builder -> builder.redisCredentialsProviderFactory(new RedisCredentialsProviderFactory() {
            @Override
            public RedisCredentialsProvider createCredentialsProvider(RedisConfiguration configuration) {
                return provider;
            }
        });
    }

    /** Without it, connections keep the first token and are dropped by Redis once it expires. */
    @Bean
    LettuceClientOptionsBuilderCustomizer entraRedisReauthentication() {
        return builder -> builder.reauthenticateBehavior(ClientOptions.ReauthenticateBehavior.ON_NEW_CREDENTIALS);
    }
}
