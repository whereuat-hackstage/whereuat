package app.whereuat.functions;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The ARM side of the hourly export against a fake management endpoint. */
class RedisExporterTest {
    private static final String DATABASE = "/subscriptions/s/resourceGroups/rg-whereuat/providers/"
            + "Microsoft.Cache/redisEnterprise/redis/databases/default";

    private final HttpServer arm = server();
    private record Reply(int status, String body) {
    }

    private final Deque<Reply> pollReplies = new ArrayDeque<>();
    private final CopyOnWriteArrayList<String> requests = new CopyOnWriteArrayList<>();
    private int startStatus = 202;
    private String operationHeader = "Azure-AsyncOperation";

    @AfterEach
    void stop() {
        arm.stop(0);
    }

    @Test
    void startsTheExportIntoTheHourFolderAndWaitsForTheOperation() throws Exception {
        pollReplies.add(new Reply(200, "{\"status\":\"InProgress\"}"));
        pollReplies.add(new Reply(200, "{\"status\":\"Succeeded\"}"));

        var folder = exporter().export();

        assertEquals("2026-12-12-18", folder);
        assertEquals("POST " + DATABASE + "/export?api-version=" + RedisExporter.API_VERSION
                + " Bearer arm-token {\"sasUri\":\"https://st/redis-backups/2026-12-12-18?sig=secret\"}", requests.getFirst());
        assertEquals(3, requests.size(), "start + two polls");
    }

    @Test
    void aFailedExportFailsTheRun() {
        pollReplies.add(new Reply(200, "{\"status\":\"Failed\",\"error\":{\"code\":\"StorageError\"}}"));

        var failure = assertThrows(IllegalStateException.class, () -> exporter().export());
        assertTrue(failure.getMessage().contains("ended with Failed") && failure.getMessage().contains("StorageError"));
    }

    @Test
    void throttlingAndServerErrorsWhilePollingAreRetried() throws Exception {
        pollReplies.add(new Reply(429, ""));
        pollReplies.add(new Reply(503, "{\"error\":{\"code\":\"ServiceUnavailable\"}}"));
        pollReplies.add(new Reply(200, "{\"status\":\"Succeeded\"}"));

        assertEquals("2026-12-12-18", exporter().export());
        assertEquals(4, requests.size(), "start + three polls");
    }

    @Test
    void aLocationOperationThatEndsWithAnEmptyNoContentSucceeds() throws Exception {
        operationHeader = "Location";
        pollReplies.add(new Reply(202, ""));
        pollReplies.add(new Reply(204, ""));

        assertEquals("2026-12-12-18", exporter().export());
    }

    @Test
    void aClientErrorWhilePollingFailsTheRun() {
        pollReplies.add(new Reply(404, "{\"error\":{\"code\":\"NotFound\"}}"));

        var failure = assertThrows(IllegalStateException.class, () -> exporter().export());
        assertTrue(failure.getMessage().contains("HTTP 404"));
    }

    @Test
    void aRejectedRequestFailsTheRun() {
        startStatus = 403;

        var failure = assertThrows(IllegalStateException.class, () -> exporter().export());
        assertTrue(failure.getMessage().contains("HTTP 403"));
    }

    private RedisExporter exporter() {
        var base = URI.create("http://127.0.0.1:" + arm.getAddress().getPort());
        var clock = Clock.fixed(Instant.parse("2026-12-12T18:00:03Z"), ZoneOffset.UTC);
        return new RedisExporter(base, DATABASE, () -> "arm-token",
                folder -> "https://st/redis-backups/" + folder + "?sig=secret", clock, Duration.ofMillis(10),
                Duration.ofSeconds(5));
    }

    private HttpServer server() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                        + exchange.getRequestHeaders().getFirst("Authorization") + (body.isEmpty() ? "" : " " + body));
                if (exchange.getRequestMethod().equals("POST")) {
                    var port = exchange.getLocalAddress().getPort();
                    exchange.getResponseHeaders().add(operationHeader, "http://127.0.0.1:" + port + "/operations/1");
                    exchange.sendResponseHeaders(startStatus, -1);
                } else {
                    var reply = pollReplies.isEmpty() ? new Reply(200, "{\"status\":\"Succeeded\"}") : pollReplies.poll();
                    var bytes = reply.body().getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(reply.status(), bytes.length == 0 ? -1 : bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
