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

/** Issues short-lived ES256 access tokens with the claims from design §11.2. */
@Component
@RequiredArgsConstructor
public class AccessTokenService {
    private final JwtEncoder jwtEncoder;
    private final AuthProperties properties;
    private final Clock clock;

    public String issue(User user) {
        return issue(user, properties.jwt().accessTokenTtl());
    }

    /** Same claims with a custom lifetime; only the load-test endpoint uses it. */
    public String issue(User user, Duration ttl) {
        var now = clock.instant();
        var jwt = properties.jwt();
        var claims = JwtClaimsSet.builder()
                .issuer(jwt.issuer())
                .subject(user.id())
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .claim("username", user.username())
                .claim("email_verified", user.isActive())
                .build();
        var header = JwsHeader.with(SignatureAlgorithm.ES256).keyId(jwt.keyId()).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }
}
