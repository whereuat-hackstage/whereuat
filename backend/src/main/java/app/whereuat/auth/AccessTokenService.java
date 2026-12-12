package app.whereuat.auth;

import app.whereuat.user.User;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;

/**
 * Issues short-lived ES256 access tokens with the claims from design §11.2. {@code sid} is the refresh-token family
 * the token came from, so a WebSocket can't be opened with it after that session is logged out.
 */
@Component
@RequiredArgsConstructor
public class AccessTokenService {
    public static final String SESSION_CLAIM = "sid";

    private final JwtEncoder jwtEncoder;
    private final AuthProperties properties;
    private final Clock clock;

    public String issue(User user, String sessionId) {
        return issue(user, sessionId, properties.jwt().accessTokenTtl());
    }

    /** Same claims with a custom lifetime and no session; only the load-test endpoint uses it. */
    public String issue(User user, Duration ttl) {
        return issue(user, null, ttl);
    }

    private String issue(User user, String sessionId, Duration ttl) {
        var now = clock.instant();
        var jwt = properties.jwt();
        var claims = JwtClaimsSet.builder()
                .issuer(jwt.issuer())
                .subject(user.id())
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .claim("username", user.username())
                .claim("email_verified", user.isActive());
        if (sessionId != null) {
            claims.claim(SESSION_CLAIM, sessionId);
        }
        var header = JwsHeader.with(SignatureAlgorithm.ES256).keyId(jwt.keyId()).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
    }
}
