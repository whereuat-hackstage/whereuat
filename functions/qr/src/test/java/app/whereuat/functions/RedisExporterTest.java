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
    private final Deque<String> pollReplies = new ArrayDeque<>();
    private final CopyOnWriteArrayList<String> requests = new CopyOnWriteArrayList<>();
    private int startStatus = 202;

    @AfterEach
    void stop() {
        arm.stop(0);
    }

    @Test
    void startsTheExportIntoTheHourFolderAndWaitsForTheOperation() throws Exception {
        pollReplies.add("{\"status\":\"InProgress\"}");
        pollReplies.add("{\"status\":\"Succeeded\"}");

        var folder = exporter().export();

        assertEquals("2026-12-12-18", folder);
        assertEquals("POST " + DATABASE + "/export?api-version=" + RedisExporter.API_VERSION
                + " Bearer arm-token {\"sasUri\":\"https://st/redis-backups/2026-12-12-18?sig=secret\"}", requests.getFirst());
        assertEquals(3, requests.size(), "start + two polls");
    }

    @Test
    void aFailedExportFailsTheRun() {
        pollReplies.add("{\"status\":\"Failed\",\"error\":{\"code\":\"StorageError\"}}");

        var failure = assertThrows(IllegalStateException.class, () -> exporter().export());
        assertTrue(failure.getMessage().contains("ended with Failed") && failure.getMessage().contains("StorageError"));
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
                    exchange.getResponseHeaders().add("Azure-AsyncOperation", "http://127.0.0.1:" + port + "/operations/1");
                    exchange.sendResponseHeaders(startStatus, -1);
                } else {
                    var reply = pollReplies.isEmpty() ? "{\"status\":\"Succeeded\"}" : pollReplies.poll();
                    var bytes = reply.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, bytes.length);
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
