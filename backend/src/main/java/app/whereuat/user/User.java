package app.whereuat.user;

import lombok.Builder;
import lombok.With;

import java.time.Instant;

@With
@Builder
public record User(
        String id,
        String username,
        String email,
        String passwordHash,
        UserStatus status,
        String locale,
        Instant createdAt,
        Instant emailVerifiedAt,
        Instant sessionsRevokedAt,
        // Load-test user written by the seeder (design §17.2); never set by sign-up.
        boolean synthetic
) {
    public boolean isActive() {
        return status == UserStatus.ACTIVE;
    }
}
