package app.whereuat.functions;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QrFunctionTest {
    static final String CODE = "abc_DEF-12345678";

    @Test
    void scannablePng() throws Exception {
        checkImage(QrFunction.png(CODE, 512));
    }

    static void checkImage(byte[] bytes) throws Exception {
        var image = ImageIO.read(new ByteArrayInputStream(bytes));
        assertEquals(512, image.getWidth());
        assertEquals(512, image.getHeight());
        var bitmap = new BinaryBitmap(new HybridBinarizer(new BufferedImageLuminanceSource(image)));
        assertEquals("whereuat://join/" + CODE, new QRCodeReader().decode(bitmap).getText());
    }

    static String token(ECKey key, String issuer, int seconds) throws Exception {
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID("test").build(),
                new JWTClaimsSet.Builder().subject("user").issuer(issuer)
                        .expirationTime(Date.from(Instant.now().plusSeconds(seconds))).build());
        jwt.sign(new ECDSASigner(key));
        return "Bearer " + jwt.serialize();
    }

    @Test
    void validatesBackendTokensAndCachesPublicKeys() throws Exception {
        var key = new ECKeyGenerator(Curve.P_256).keyID("test").generate();
        var requests = new AtomicInteger();
        int port = Integer.getInteger("qr.test.jwksPort", 0);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/.well-known/jwks.json", exchange -> {
            requests.incrementAndGet();
            byte[] data = new JWKSet(key.toPublicJWK()).toString().getBytes();
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, data.length);
            try (var out = exchange.getResponseBody()) { out.write(data); }
        });
        server.start();
        try {
            var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/.well-known/jwks.json");
            var verifier = new TokenVerifier(uri, "whereuat");
            assertFalse(verifier.accepts(""));
            assertFalse(verifier.accepts("Bearer invalid"));
            assertTrue(verifier.accepts(token(key, "whereuat", 300)));
            assertTrue(verifier.accepts(token(key, "whereuat", -5)));
            assertFalse(verifier.accepts(token(key, "other", 300)));
            assertFalse(verifier.accepts(token(key, "whereuat", -120)));
            assertFalse(verifier.accepts(token(new ECKeyGenerator(Curve.P_256).generate(), "whereuat", 300)));
            assertEquals(1, requests.get());
            if (port != 0) checkLocalHost(token(key, "whereuat", 300));
        } finally {
            server.stop(0);
        }
    }

    private static void checkLocalHost(String bearer) throws Exception {
        var client = HttpClient.newHttpClient();
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:7071/api/qr/" + CODE))
                .timeout(java.time.Duration.ofSeconds(30));
        var bytes = HttpResponse.BodyHandlers.ofByteArray();
        assertEquals(401, client.send(request.build(), bytes).statusCode());
        request.header("Authorization", bearer);
        var response = client.send(request.build(), bytes);
        assertEquals(200, response.statusCode());
        checkImage(response.body());
        assertEquals("private, max-age=31536000, immutable",
                response.headers().firstValue("Cache-Control").orElseThrow());
        String tag = response.headers().firstValue("ETag").orElseThrow();
        assertEquals(304, client.send(request.header("If-None-Match", tag).build(), bytes).statusCode());
        request.uri(URI.create("http://127.0.0.1:7071/api/qr/" + CODE + "?size=9999"));
        assertEquals(400, client.send(request.build(), bytes).statusCode());
    }
}
