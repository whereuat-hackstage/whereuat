package app.whereuat.functions;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.qrcode.QRCodeWriter;
import com.microsoft.azure.functions.annotation.AuthorizationLevel;
import com.microsoft.azure.functions.ExecutionContext;
import com.microsoft.azure.functions.HttpMethod;
import com.microsoft.azure.functions.HttpRequestMessage;
import com.microsoft.azure.functions.HttpResponseMessage;
import com.microsoft.azure.functions.HttpStatus;
import com.microsoft.azure.functions.annotation.BindingName;
import com.microsoft.azure.functions.annotation.FunctionName;
import com.microsoft.azure.functions.annotation.HttpTrigger;
import com.nimbusds.jose.JOSEException;
import java.net.MalformedURLException;
import java.util.Map;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Optional;

public class QrFunction {
    private static final int MIN_SIZE = 128;
    private static final int DEFAULT_SIZE = 512;
    private static final int MAX_SIZE = 1024;

    // Shared across invocations in this worker so the JWKS cache survives each request.
    private static TokenVerifier verifier;

    private static synchronized TokenVerifier tokens() throws MalformedURLException {
        if (verifier == null) {
            var env = System.getenv();
            verifier = new TokenVerifier(URI.create(env.get("WHEREUAT_JWKS_URL")),
                    env.getOrDefault("WHEREUAT_JWT_ISSUER", "whereuat"));
        }
        return verifier;
    }

    boolean authorized(String header) throws MalformedURLException, JOSEException {
        return tokens().accepts(header);
    }

    @FunctionName("Qr")
    public HttpResponseMessage run(
            @HttpTrigger(name = "req", methods = HttpMethod.GET, route = "qr/{joinCode}",
                    authLevel = AuthorizationLevel.ANONYMOUS) HttpRequestMessage<Optional<String>> request,
            @BindingName("joinCode") String code, ExecutionContext context) {
        try {
            if (!authorized(header(request, "Authorization"))) {
                return request.createResponseBuilder(HttpStatus.UNAUTHORIZED)
                        .header("WWW-Authenticate", "Bearer").header("Cache-Control", "no-store").build();
            }
        } catch (Exception unavailable) {
            context.getLogger().warning(unavailable.getClass().getName());
            return error(request, HttpStatus.SERVICE_UNAVAILABLE);
        }

        String rawSize = request.getQueryParameters().getOrDefault("size", Integer.toString(DEFAULT_SIZE));
        if (!code.matches("[A-Za-z0-9_-]{1,64}") || !rawSize.matches("[0-9]{1,4}"))
            return error(request, HttpStatus.BAD_REQUEST);
        int size = Integer.parseInt(rawSize);
        if (size < MIN_SIZE || size > MAX_SIZE) return error(request, HttpStatus.BAD_REQUEST);

        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest((code + ":" + size).getBytes(StandardCharsets.US_ASCII));
            String tag = "\"" + HexFormat.of().formatHex(hash) + "\"";
            boolean cached = Arrays.stream(header(request, "If-None-Match").split(","))
                    .map(String::trim).anyMatch(t -> t.equals("*") || t.equals(tag) || t.equals("W/" + tag));
            var response = request.createResponseBuilder(cached ? HttpStatus.NOT_MODIFIED : HttpStatus.OK)
                    .header("ETag", tag)
                    .header("Cache-Control", "private, max-age=31536000, immutable");
            if (!cached) response.header("Content-Type", "image/png").body(png(code, size));
            return response.build();
        } catch (Exception failure) {
            context.getLogger().warning(failure.getClass().getName());
            // Neither the request URL nor exception details may expose the join code.
            return error(request, HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    static byte[] png(String code, int size) throws Exception {
        var matrix = new QRCodeWriter().encode("whereuat://join/" + code, BarcodeFormat.QR_CODE, size, size);
        var output = new ByteArrayOutputStream();
        MatrixToImageWriter.writeToStream(matrix, "PNG", output);
        return output.toByteArray();
    }

    private static String header(HttpRequestMessage<?> request, String name) {
        return request.getHeaders().entrySet().stream().filter(e -> name.equalsIgnoreCase(e.getKey()))
                .map(Map.Entry::getValue).findFirst().orElse("");
    }

    private static HttpResponseMessage error(HttpRequestMessage<?> request, HttpStatus status) {
        return request.createResponseBuilder(status).header("Cache-Control", "no-store").build();
    }
}
