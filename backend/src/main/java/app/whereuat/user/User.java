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
        Instant sessionsRevokedAt
) {
    public boolean isActive() {
        return status == UserStatus.ACTIVE;
    }
}
