package app.whereuat.auth;

import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.concurrent.Semaphore;

/**
 * Argon2id with the OWASP parameters (m = 19 MiB, t = 2, p = 1). A semaphore caps concurrent hashes so a
 * burst of sign-ups or logins can't exhaust replica memory.
 */
@Slf4j
@Component
public class PasswordHasher {
    private final Argon2PasswordEncoder encoder = new Argon2PasswordEncoder(16, 32, 1, 19 * 1024, 2);
    private final Semaphore permits;
    /** Compared against when the user doesn't exist, so response timing doesn't reveal which accounts exist. */
    private final String dummyHash;

    public PasswordHasher(AuthProperties properties) {
        this.permits = new Semaphore(Math.max(1, properties.passwordHashConcurrency()), true);
        this.dummyHash = encoder.encode("dummy-password-for-timing");
    }

    public String hash(String rawPassword) {
        return withPermit(() -> encoder.encode(rawPassword));
    }

    public boolean matches(String rawPassword, String hash) {
        return withPermit(() -> encoder.matches(rawPassword, hash));
    }

    public void simulateMatch(String rawPassword) {
        matches(rawPassword, dummyHash);
    }

    private <T> T withPermit(java.util.function.Supplier<T> work) {
        try {
            permits.acquire();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to hash a password", exception);
        }
        try {
            return work.get();
        } finally {
            permits.release();
        }
    }
}
