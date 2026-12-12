package app.whereuat.auth;

import app.whereuat.user.User;
import app.whereuat.user.UserStore;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.time.temporal.ChronoUnit;

/**
 * Access tokens are stateless for the REST API, but a WebSocket outlives them, so CONNECT also checks that the
 * token's session hasn't ended since it was issued (design §11.2).
 */
@Component
@RequiredArgsConstructor
public class AccessTokenRevocation {
    private final UserStore userStore;
    private final RefreshTokenService refreshTokens;

    public boolean isRevoked(Jwt jwt) {
        var user = userStore.findById(jwt.getSubject()).filter(User::isActive);
        if (user.isEmpty()) {
            return true;
        }
        var revokedAt = user.get().sessionsRevokedAt();
        // iat has whole seconds: a token from the second of the revocation counts as revoked, and the client
        // refreshes (with a session issued later) and reconnects.
        if (revokedAt != null && (jwt.getIssuedAt() == null
                || !jwt.getIssuedAt().isAfter(revokedAt.truncatedTo(ChronoUnit.SECONDS)))) {
            return true;
        }
        var sessionId = jwt.getClaimAsString(AccessTokenService.SESSION_CLAIM);
        return sessionId != null && refreshTokens.isRevoked(sessionId);
    }
}
