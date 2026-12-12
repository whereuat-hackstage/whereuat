package app.whereuat.loadtest;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Load-test token minting (design §17.2). Off by default.
 *
 * @param enabled  registers {@code POST /internal/test/tokens}; when false the endpoint returns 404
 * @param secret   shared secret the load generator sends in {@code X-Loadtest-Secret} (Key Vault in Azure)
 * @param tokenTtl lifetime of the minted access tokens, long enough for one test run
 */
@ConfigurationProperties("whereuat.loadtest")
public record LoadTestProperties(boolean enabled, String secret, Duration tokenTtl) {
}
