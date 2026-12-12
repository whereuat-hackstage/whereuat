package app.whereuat.functions;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.proc.BadJOSEException;
import java.net.MalformedURLException;
import java.text.ParseException;
import java.net.URI;
import java.util.Set;

final class TokenVerifier {
    private final DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();

    TokenVerifier(URI jwks, String issuer) throws MalformedURLException {
        var http = new DefaultResourceRetriever(2_000, 2_000, 50_000);
        var keys = JWKSourceBuilder.<SecurityContext>create(jwks.toURL(), http)
                .cache(300_000, 3_000).rateLimited(5_000).build();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.ES256, keys));
        var claims = new DefaultJWTClaimsVerifier<SecurityContext>(
                new JWTClaimsSet.Builder().issuer(issuer).build(), Set.of("sub", "exp"));
        claims.setMaxClockSkew(30);
        processor.setJWTClaimsSetVerifier(claims);
    }

    boolean accepts(String header) throws JOSEException {
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) return false;
        try {
            var claims = processor.process(header.substring(7), null);
            return !claims.getSubject().isBlank();
        } catch (ParseException | BadJOSEException invalid) {
            return false;
        }
    }
}
