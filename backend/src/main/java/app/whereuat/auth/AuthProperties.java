package app.whereuat.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Authentication settings (design §11).
 *
 * @param pendingUserTtl          unverified accounts (and their username/email reservations) expire after this
 * @param refreshTokenTtl         lifetime of a refresh token
 * @param passwordHashConcurrency max concurrent Argon2id hashes per replica (each uses ~19 MiB)
 * @param codeSecret              HMAC key used to hash verification/reset codes before storing them
 */
@ConfigurationProperties("whereuat.auth")
public record AuthProperties(
        Duration pendingUserTtl,
        Duration refreshTokenTtl,
        int passwordHashConcurrency,
        String codeSecret,
        Jwt jwt,
        Code code,
        RateLimits rateLimits
) {
    /**
     * @param privateKey        PKCS#8 PEM of the EC P-256 signing key (from Key Vault in Azure)
     * @param publicKey         X.509 PEM of the matching public key
     * @param allowEphemeralKey generate a throw-away key pair at startup when no key is configured (local only)
     */
    public record Jwt(String issuer, Duration accessTokenTtl, String keyId, String privateKey, String publicKey,
                      boolean allowEphemeralKey) {
    }

    public record Code(Duration ttl, int maxAttempts, Duration resendCooldown, int maxSendsPerHour) {
    }

    /** Per-account limits only; per-IP throttling is done at the deployment edge (design §11.5). */
    public record RateLimits(int loginPerMinute, int forgotPasswordPerHour) {
    }
}
