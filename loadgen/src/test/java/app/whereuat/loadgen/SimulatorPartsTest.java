package app.whereuat.loadgen;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SimulatorPartsTest {

    @Test
    void stompFramesRoundTrip() {
        var text = Stomp.frame("SEND", "{\"lat\":1}", "destination", "/app/location", "content-type", "application/json");
        assertThat(text).isEqualTo("SEND\ndestination:/app/location\ncontent-type:application/json\n\n{\"lat\":1}\0");

        var frame = Stomp.parse(text);
        assertThat(frame.command()).isEqualTo("SEND");
        assertThat(frame.headers()).containsEntry("destination", "/app/location");
        assertThat(frame.body()).isEqualTo("{\"lat\":1}");
    }

    @Test
    void parsesServerFramesAndSkipsHeartbeats() {
        assertThat(Stomp.parse("\n")).isNull();
        assertThat(Stomp.parse("CONNECTED\r\nversion:1.2\r\nheart-beat:20000,0\r\n\r\n\0").headers())
                .containsEntry("heart-beat", "20000,0");
        assertThat(Stomp.parse("ERROR\nmessage:FORBIDDEN\n\n\0").headers()).containsEntry("message", "FORBIDDEN");
    }

    @Test
    void histogramPercentiles() {
        var histogram = new Histogram();
        assertThat(histogram.percentile(50)).isEqualTo(-1);
        for (int ms = 1; ms <= 100; ms++) {
            histogram.record(ms);
        }
        histogram.record(999_999);
        assertThat(histogram.count()).isEqualTo(101);
        assertThat(histogram.percentile(50)).isEqualTo(51);
        assertThat(histogram.percentile(99)).isEqualTo(100);
        assertThat(histogram.percentile(100)).isEqualTo(60_000);
    }

    @Test
    void countsDeliveredLostAndIgnoresGroupEvents() {
        var config = new SimulatorConfig(URI.create("http://backend"), "secret", 0, 2, Duration.ofMinutes(1), 10,
                1, 0, 0, new double[] {44, 26, 45, 27});
        var sim = new Simulator(config, LoadgenConfig.fromEnv(Map.of("SEED_USERS", "2")));
        var watcher = new SimUser("synth-000001", "token", List.of("g1"), true, sim);
        watcher.online = true;
        watcher.watchedGroup = "g1";
        long now = System.nanoTime();
        watcher.expect("synth-000002", 44.42681, 26.10255, "g1", 1, now);
        watcher.expect("synth-000002", 44.5, 26.2, "g1", 2, now);

        watcher.handle(Stomp.parse(Stomp.frame("MESSAGE",
                "[{\"groupIds\":[\"g1\"],\"userId\":\"synth-000002\",\"lat\":44.42681,\"lng\":26.10255,\"ts\":1}]",
                "subscription", "q", "destination", "/user/queue/locations")));
        // A group event from #42 on the topic subscription is neither a location nor an error.
        watcher.handle(Stomp.parse(Stomp.frame("MESSAGE",
                "{\"type\":\"member.online\",\"groupId\":\"g1\",\"userId\":\"synth-000002\"}",
                "subscription", "g", "destination", "/topic/group.g1")));
        watcher.sweep(now + Duration.ofSeconds(11).toNanos());

        assertThat(sim.delivered.sum()).isEqualTo(1);
        assertThat(sim.lost.sum()).isEqualTo(1);
        assertThat(sim.errorFrames.sum()).isZero();
        assertThat(sim.latencyMs.count()).isEqualTo(1);
    }

    @Test
    void roundsLikeTheBackendAndBuildsTheSocketUrl() {
        assertThat(SimUser.round(44.4268123)).isEqualTo(44.42681);
        assertThat(SimUser.wsUri(URI.create("http://backend"))).isEqualTo(URI.create("ws://backend/ws"));
        assertThat(SimUser.wsUri(URI.create("https://api.example.com/"))).isEqualTo(URI.create("wss://api.example.com/ws"));
    }
}
