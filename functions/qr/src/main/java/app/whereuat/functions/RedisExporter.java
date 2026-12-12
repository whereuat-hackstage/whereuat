package app.whereuat.functions;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Starts the export of the Azure Managed Redis database to {@code redis-backups/{yyyy-MM-dd-HH}} and waits for it
 * to finish (design §6.4). A failure throws, so the run is marked failed and the error reaches App Insights (#25).
 */
final class RedisExporter {
    static final String API_VERSION = "2025-07-01";
    private static final DateTimeFormatter FOLDER = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH").withZone(ZoneOffset.UTC);
    private static final Pattern STATUS = Pattern.compile("\"status\"\\s*:\\s*\"([A-Za-z]+)\"");

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final URI armEndpoint;
    private final String databaseId;
    private final Supplier<String> armToken;
    /** Folder name -> SAS URI that lets the cache write into that folder. */
    private final Function<String, String> folderSasUri;
    private final Clock clock;
    private final Duration pollInterval;
    private final Duration timeout;

    RedisExporter(URI armEndpoint, String databaseId, Supplier<String> armToken, Function<String, String> folderSasUri,
                  Clock clock, Duration pollInterval, Duration timeout) {
        this.armEndpoint = armEndpoint;
        this.databaseId = databaseId;
        this.armToken = armToken;
        this.folderSasUri = folderSasUri;
        this.clock = clock;
        this.pollInterval = pollInterval;
        this.timeout = timeout;
    }

    /** Returns the folder the export was written to. */
    String export() throws IOException, InterruptedException {
        var folder = FOLDER.format(clock.instant());
        var body = "{\"sasUri\":\"" + folderSasUri.apply(folder).replace("\"", "\\\"") + "\"}";
        var start = http.send(request(armEndpoint.resolve(databaseId + "/export?api-version=" + API_VERSION))
                .POST(HttpRequest.BodyPublishers.ofString(body)).header("Content-Type", "application/json").build(),
                HttpResponse.BodyHandlers.ofString());
        if (start.statusCode() == 200) {
            return folder;
        }
        if (start.statusCode() != 202) {
            throw new IllegalStateException("Redis export was rejected: HTTP " + start.statusCode() + " " + start.body());
        }
        var operation = start.headers().firstValue("Azure-AsyncOperation")
                .or(() -> start.headers().firstValue("Location"))
                .orElseThrow(() -> new IllegalStateException("Redis export accepted without an operation to poll"));
        var deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            Thread.sleep(pollInterval.toMillis());
            var poll = http.send(request(URI.create(operation)).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (poll.statusCode() == 202) {
                continue;
            }
            var matcher = STATUS.matcher(poll.body());
            var status = matcher.find() ? matcher.group(1) : (poll.statusCode() == 200 ? "Succeeded" : "Unknown");
            switch (status) {
                case "Succeeded" -> {
                    return folder;
                }
                case "Failed", "Canceled", "Unknown" -> throw new IllegalStateException(
                        "Redis export to " + folder + " ended with " + status + ": " + poll.body());
                default -> { }
            }
        }
        throw new IllegalStateException("Redis export to " + folder + " did not finish within " + timeout);
    }

    private HttpRequest.Builder request(URI uri) {
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).header("Authorization", "Bearer " + armToken.get());
    }
}
