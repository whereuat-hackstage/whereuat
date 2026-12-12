package app.whereuat.realtime;

import app.whereuat.auth.AccessTokenService;
import app.whereuat.auth.AuthService;
import app.whereuat.auth.RefreshTokenService;
import app.whereuat.beacon.BeaconStore;
import app.whereuat.group.GroupService;
import app.whereuat.user.User;
import app.whereuat.user.UserStatus;
import app.whereuat.user.UserStore;
import com.jayway.jsonpath.JsonPath;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.lang.reflect.Type;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** STOMP end to end on one replica: real WebSocket client, real Redis. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "whereuat.auth.code-secret=test-secret",
        "whereuat.auth.jwt.allow-ephemeral-key=true",
        "whereuat.email.mode=log"
})
class RealtimeIntegrationTest {

    @Container
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8").withExposedPorts(6379);

    @Value("${local.server.port}")
    int port;

    @Autowired
    UserStore userStore;

    @Autowired
    AccessTokenService accessTokens;

    @Autowired
    GroupService groups;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    MeterRegistry meters;

    @Autowired
    RefreshTokenService refreshTokens;

    @Autowired
    AuthService auth;

    @Autowired
    UserConnections userConnections;

    @Autowired
    BeaconStore beacons;

    private final WebSocketStompClient client = stompClient();

    private record TestUser(String id, String token) {
    }

    /** A connected client: its {@code /user/queue/locations} frames and ERROR frames. */
    private record Client(StompSession session, BlockingQueue<String> locations, BlockingQueue<String> errors) {
    }

    @Test
    void twoMembersInOneGroupSeeEachOtherMove() throws Exception {
        var alice = newUser();
        var bob = newUser();
        var groupId = groupOf(alice, bob);
        var aliceClient = connect(alice);
        var bobClient = connect(bob);
        watch(aliceClient, groupId);
        watch(bobClient, groupId);

        sendLocation(bobClient, "{\"lat\":44.4268123,\"lng\":26.1025456,\"acc\":8.5,\"bat\":77}");

        var frame = next(aliceClient.locations());
        assertThat(JsonPath.<List<String>>read(frame, "$[0].groupIds")).containsExactly(groupId);
        assertThat(JsonPath.<String>read(frame, "$[0].userId")).isEqualTo(bob.id());
        assertThat(JsonPath.<Double>read(frame, "$[0].lat")).isEqualTo(44.42681);
        assertThat(JsonPath.<Double>read(frame, "$[0].lng")).isEqualTo(26.10255);
        assertThat(JsonPath.<Integer>read(frame, "$[0].bat")).isEqualTo(77);
        assertThat(redis.<String, String>opsForHash().entries("loc:" + bob.id()))
                .containsEntry("lat", "44.42681").containsEntry("accuracy", "8.5").containsEntry("battery", "77")
                .containsKey("ts");
        assertThat(redis.getExpire("loc:" + bob.id())).isBetween(86_000L, 86_400L);

        sendLocation(aliceClient, "{\"lat\":44.43,\"lng\":26.1}");
        assertThat(JsonPath.<String>read(next(bobClient.locations()), "$[0].userId")).isEqualTo(alice.id());
        assertThat(bobClient.locations().poll(500, TimeUnit.MILLISECONDS)).as("own location not echoed").isNull();
    }

    @Test
    void openingTheMapSendsTheOtherMembersLatestLocations() throws Exception {
        var alice = newUser();
        var bob = newUser();
        var groupId = groupOf(alice, bob);
        redis.opsForHash().putAll("loc:" + bob.id(), Map.of("lat", "44.4", "lng", "26.1", "ts", "1797066000"));
        redis.opsForHash().putAll("loc:" + alice.id(), Map.of("lat", "1.0", "lng", "2.0", "ts", "1797066000"));

        var snapshot = watch(connect(alice), groupId);

        assertThat(JsonPath.<List<String>>read(snapshot, "$[*].userId")).containsExactly(bob.id());
        assertThat(JsonPath.<Integer>read(snapshot, "$[0].ts")).isEqualTo(1797066000);
    }

    @Test
    void locationsFasterThanOnePerFourSecondsAreDropped() throws Exception {
        var alice = newUser();
        var bob = newUser();
        var groupId = groupOf(alice, bob);
        var aliceClient = connect(alice);
        var bobClient = connect(bob);
        watch(aliceClient, groupId);
        var throttled = meters.counter("whereuat.location.throttled").count();

        sendLocation(bobClient, "{\"lat\":10,\"lng\":10}");
        sendLocation(bobClient, "{\"lat\":20,\"lng\":20}");

        // Frames of one session can be handled in parallel, so either one may be the one that gets through.
        var delivered = JsonPath.<Double>read(next(aliceClient.locations()), "$[0].lat");
        assertThat(delivered).isIn(10.0, 20.0);
        assertThat(aliceClient.locations().poll(1, TimeUnit.SECONDS)).isNull();
        assertThat(redis.opsForHash().get("loc:" + bob.id(), "lat")).isEqualTo(delivered.toString());
        assertThat(meters.counter("whereuat.location.throttled").count()).isEqualTo(throttled + 1);
    }

    @Test
    void invalidLocationsAreDroppedAndTheSessionStaysOpen() throws Exception {
        var alice = newUser();
        var bob = newUser();
        var groupId = groupOf(alice, bob);
        var aliceClient = connect(alice);
        var bobClient = connect(bob);
        watch(aliceClient, groupId);

        sendLocation(bobClient, "{\"lat\":91,\"lng\":10}");
        sendLocation(bobClient, "not json");
        sendLocation(bobClient, "{\"lat\":45}");

        assertThat(aliceClient.locations().poll(1, TimeUnit.SECONDS)).isNull();
        assertThat(redis.hasKey("loc:" + bob.id())).isFalse();
        sendLocation(bobClient, "{\"lat\":45,\"lng\":25}");
        assertThat(JsonPath.<Double>read(next(aliceClient.locations()), "$[0].lat")).isEqualTo(45.0);
    }

    @Test
    void connectingWithoutAValidAccessTokenIsRejected() {
        assertThatThrownBy(() -> connect(null)).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> connect(new TestUser("x", "not-a-jwt"))).isInstanceOf(Exception.class);
    }

    @Test
    void endedSessionsCannotReconnectWithTheirAccessTokens() throws Exception {
        var loggedOut = newAccount();
        var session = refreshTokens.issue(loggedOut.id());
        var loggedOutToken = new TestUser(loggedOut.id(), accessTokens.issue(loggedOut, session.id()));
        connect(loggedOutToken).session().disconnect();
        auth.logout(session.refreshToken());
        assertThatThrownBy(() -> connect(loggedOutToken)).as("after logout").isInstanceOf(Exception.class);

        var reset = newAccount();
        var resetToken = new TestUser(reset.id(), accessTokens.issue(reset, UUID.randomUUID().toString()));
        userStore.revokeSessions(reset.id(), Instant.now());
        assertThatThrownBy(() -> connect(resetToken)).as("after password reset").isInstanceOf(Exception.class);

        var deleted = newAccount();
        var deletedToken = new TestUser(deleted.id(), accessTokens.issue(deleted, UUID.randomUUID().toString()));
        userStore.delete(deleted);
        assertThatThrownBy(() -> connect(deletedToken)).as("after deletion").isInstanceOf(Exception.class);
    }

    @Test
    void logoutClosesOnlyThatSessionsSockets() throws Exception {
        var user = newAccount();
        var phone = refreshTokens.issue(user.id());
        var tablet = refreshTokens.issue(user.id());
        var phoneClient = connect(new TestUser(user.id(), accessTokens.issue(user, phone.id())));
        var tabletClient = connect(new TestUser(user.id(), accessTokens.issue(user, tablet.id())));

        auth.logout(phone.refreshToken());

        await(() -> !phoneClient.session().isConnected());
        Thread.sleep(300);
        assertThat(tabletClient.session().isConnected()).isTrue();
    }

    @Test
    void socketsCloseOnceTheirAccessTokenExpires() throws Exception {
        // Also what bounds a revocation this replica missed on the backplane.
        var user = newAccount();
        var client = connect(new TestUser(user.id(), accessTokens.issue(user, Duration.ofSeconds(2))));
        userConnections.sweep();
        Thread.sleep(300);
        assertThat(client.session().isConnected()).as("still valid").isTrue();

        Thread.sleep(2_000);
        userConnections.sweep();

        await(() -> !client.session().isConnected());
    }

    @Test
    void nonMembersCannotWatchAGroup() throws Exception {
        var owner = newUser();
        var stranger = newUser();
        var groupId = groups.create(owner.id(), "Private").id();
        var strangerClient = connect(stranger);

        subscribe(strangerClient.session(), "/topic/group." + groupId);

        assertThat(next(strangerClient.errors())).contains("FORBIDDEN");
        assertThat(strangerClient.locations().poll(500, TimeUnit.MILLISECONDS)).as("no snapshot").isNull();
    }

    @Test
    void clientsCanOnlySendToTheLocationDestination() throws Exception {
        var alice = newUser();
        var bob = newUser();
        var groupId = groupOf(alice, bob);
        var aliceClient = connect(alice);
        var bobClient = connect(bob);
        var aliceTopic = subscribe(aliceClient.session(), "/topic/group." + groupId);
        next(aliceClient.locations());

        var headers = new StompHeaders();
        headers.setDestination("/topic/group." + groupId);
        bobClient.session().send(headers, "{\"type\":\"group.deleted\"}".getBytes(StandardCharsets.UTF_8));

        assertThat(next(bobClient.errors())).contains("FORBIDDEN");
        // The server's own events (Bob going offline after the ERROR) are fine; the forged one must not arrive.
        Thread.sleep(500);
        assertThat(aliceTopic).noneMatch(frame -> frame.contains("group.deleted"));
    }

    @Test
    void clientsCannotForgeServerFramesOrSkipTheTokenCheck() throws Exception {
        var alice = newUser();
        var mallory = newUser();
        var groupId = groupOf(alice, mallory);
        var aliceClient = connect(alice);
        watch(aliceClient, groupId);

        var unauthenticated = rawSession();
        unauthenticated.session().sendMessage(new TextMessage("STOMP\naccept-version:1.2\nhost:localhost\n\n\0"));
        assertThat(next(unauthenticated.frames())).startsWith("ERROR").contains("UNAUTHORIZED");

        var forger = rawSession();
        forger.session().sendMessage(new TextMessage(
                "CONNECT\naccept-version:1.2\nhost:localhost\nAuthorization:Bearer " + mallory.token() + "\n\n\0"));
        assertThat(next(forger.frames())).startsWith("CONNECTED");
        forger.session().sendMessage(new TextMessage("MESSAGE\ndestination:/user/" + alice.id()
                + "/queue/locations\ncontent-type:application/json\n\n[{\"userId\":\"forged\"}]\0"));

        assertThat(next(forger.frames())).startsWith("ERROR").contains("FORBIDDEN");
        assertThat(aliceClient.locations().poll(500, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void anOfflineMemberIsLocatedThroughTheBluetoothOfANearbyPhone() throws Exception {
        var alice = newUser();
        var bob = newUser();
        var groupId = groupOf(alice, bob);
        var bobBeacon = beacons.beaconOf(bob.id());
        // Bob's own last position is two minutes old: his phone has no internet.
        var old = Long.toString(Instant.now().minusSeconds(120).getEpochSecond());
        redis.opsForHash().putAll("loc:" + bob.id(), Map.of("lat", "44.0", "lng", "28.0", "battery", "40", "ts", old));
        var aliceClient = connect(alice);
        watch(aliceClient, groupId);
        // A stranger's phone hears Bob's beacon (and its own, which is ignored).
        var stranger = newUser();
        var strangerClient = connect(stranger);

        sendSightings(strangerClient, 43.96412, 28.637, 5, Map.of(bobBeacon, -59, beacons.beaconOf(stranger.id()), -40));

        var frame = next(aliceClient.locations());
        assertThat(JsonPath.<List<String>>read(frame, "$[*].userId")).containsExactly(bob.id());
        assertThat(JsonPath.<Double>read(frame, "$[0].lat")).isEqualTo(43.96412);
        assertThat(JsonPath.<Double>read(frame, "$[0].acc")).isEqualTo(6.0);
        assertThat(JsonPath.<String>read(frame, "$[0].src")).isEqualTo("ble");
        assertThat(redis.<String, String>opsForHash().entries("loc:" + bob.id()))
                .containsEntry("src", "ble").containsEntry("rssi", "-59").doesNotContainKey("battery");
        assertThat(redis.hasKey("loc:" + stranger.id())).isFalse();

        // Back online: his own fix replaces the relayed one completely.
        sendLocation(connect(bob), "{\"lat\":43.97,\"lng\":28.64}");
        assertThat(next(aliceClient.locations())).contains(bob.id()).doesNotContain("\"src\"");
        assertThat(redis.<String, String>opsForHash().entries("loc:" + bob.id()))
                .doesNotContainKeys("src", "rssi").containsEntry("lat", "43.97");
    }

    @Test
    void aMemberWhoSendsTheirOwnPositionIsNotRelayed() throws Exception {
        var alice = newUser();
        var bob = newUser();
        var groupId = groupOf(alice, bob);
        var now = Long.toString(Instant.now().getEpochSecond());
        redis.opsForHash().putAll("loc:" + bob.id(), Map.of("lat", "44.0", "lng", "28.0", "ts", now));
        var aliceClient = connect(alice);
        watch(aliceClient, groupId);

        sendSightings(connect(newUser()), 43.9, 28.6, 5, Map.of(beacons.beaconOf(bob.id()), -50));

        assertThat(aliceClient.locations().poll(1, TimeUnit.SECONDS)).isNull();
        assertThat(redis.opsForHash().get("loc:" + bob.id(), "lat")).isEqualTo("44.0");
    }

    @Test
    void onlySharingUsersAreRelayedAndOnlyByACloserPhoneWithin15Seconds() throws Exception {
        var alice = newUser();
        var bob = newUser();
        var groupId = groupOf(alice, bob);
        var bobBeacon = beacons.beaconOf(bob.id());
        var aliceClient = connect(alice);
        watch(aliceClient, groupId);

        sendSightings(connect(newUser()), 43.0, 28.0, 5, Map.of(bobBeacon, -50));
        assertThat(aliceClient.locations().poll(1, TimeUnit.SECONDS)).as("never shared a position").isNull();
        assertThat(redis.hasKey("loc:" + bob.id())).isFalse();

        var old = Long.toString(Instant.now().minusSeconds(120).getEpochSecond());
        redis.opsForHash().putAll("loc:" + bob.id(), Map.of("lat", "44.0", "lng", "28.0", "ts", old));
        sendSightings(connect(newUser()), 43.1, 28.1, 5, Map.of(bobBeacon, -80));
        assertThat(JsonPath.<Double>read(next(aliceClient.locations()), "$[0].lat")).isEqualTo(43.1);
        sendSightings(connect(newUser()), 43.2, 28.2, 5, Map.of(bobBeacon, -90));
        assertThat(aliceClient.locations().poll(1, TimeUnit.SECONDS)).as("further away").isNull();
        sendSightings(connect(newUser()), 43.3, 28.3, 5, Map.of(bobBeacon, -45));
        assertThat(JsonPath.<Double>read(next(aliceClient.locations()), "$[0].lat")).isEqualTo(43.3);
    }

    @Test
    void eachUserGetsOneStableBeaconId() throws Exception {
        var bob = newUser();
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/me/beacon"))
                .header("Authorization", "Bearer " + bob.token()).build();
        try (var http = HttpClient.newHttpClient()) {
            var first = JsonPath.<String>read(http.send(request, HttpResponse.BodyHandlers.ofString()).body(),
                    "$.data.beaconId");
            var second = JsonPath.<String>read(http.send(request, HttpResponse.BodyHandlers.ofString()).body(),
                    "$.data.beaconId");

            assertThat(first).matches("[0-9a-f]{16}").isEqualTo(second);
            assertThat(beacons.userOf(first)).contains(bob.id());
            assertThat(beacons.beaconOf(newUser().id())).isNotEqualTo(first);
        }
    }

    private record RawSession(WebSocketSession session, BlockingQueue<String> frames) {
    }

    private RawSession rawSession() throws Exception {
        var frames = new LinkedBlockingQueue<String>();
        var session = new StandardWebSocketClient().execute(new TextWebSocketHandler() {
            @Override
            protected void handleTextMessage(WebSocketSession session, TextMessage message) {
                frames.add(message.getPayload());
            }
        }, "ws://localhost:" + port + "/ws").get(5, TimeUnit.SECONDS);
        return new RawSession(session, frames);
    }

    private TestUser newUser() {
        var user = newAccount();
        return new TestUser(user.id(), accessTokens.issue(user, UUID.randomUUID().toString()));
    }

    private User newAccount() {
        var id = UUID.randomUUID().toString();
        var username = "user_" + id.substring(0, 8);
        var user = User.builder().id(id).username(username).email(username + "@example.com").passwordHash("unused")
                .status(UserStatus.PENDING).locale("en").createdAt(Instant.now()).build();
        userStore.createPending(user, Duration.ofHours(1));
        userStore.activate(user, Instant.now());
        return user.withStatus(UserStatus.ACTIVE);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("condition within 5 s").isLessThan(deadline);
            Thread.sleep(50);
        }
    }

    private String groupOf(TestUser owner, TestUser member) {
        var group = groups.create(owner.id(), "Crew");
        groups.join(member.id(), group.joinCode());
        return group.id();
    }

    private Client connect(TestUser user) throws Exception {
        var errors = new LinkedBlockingQueue<String>();
        var headers = new StompHeaders();
        if (user != null) {
            headers.add("Authorization", "Bearer " + user.token());
        }
        var session = client.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(), headers,
                new StompSessionHandlerAdapter() {
                    @Override
                    public Type getPayloadType(StompHeaders frameHeaders) {
                        return byte[].class;
                    }

                    @Override
                    public void handleFrame(StompHeaders frameHeaders, Object payload) {
                        errors.add(String.valueOf(frameHeaders.getFirst("message")));
                    }
                }).get(5, TimeUnit.SECONDS);
        // Clients subscribe to their queue right after CONNECT, before opening any map.
        return new Client(session, subscribe(session, "/user/queue/locations"), errors);
    }

    /** Opens the group's map and returns the snapshot frame. */
    private String watch(Client client, String groupId) throws InterruptedException {
        subscribe(client.session(), "/topic/group." + groupId);
        return next(client.locations());
    }

    private static BlockingQueue<String> subscribe(StompSession session, String destination) {
        var frames = new LinkedBlockingQueue<String>();
        session.subscribe(destination, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return byte[].class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                frames.add(new String((byte[]) payload, StandardCharsets.UTF_8));
            }
        });
        return frames;
    }

    private static void sendLocation(Client client, String json) {
        var headers = new StompHeaders();
        headers.setDestination("/app/location");
        headers.setContentType(MimeTypeUtils.APPLICATION_JSON);
        client.session().send(headers, json.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendSightings(Client client, double lat, double lng, double acc, Map<String, Integer> heard) {
        var beaconsJson = heard.entrySet().stream()
                .map(entry -> "{\"id\":\"" + entry.getKey() + "\",\"rssi\":" + entry.getValue() + "}")
                .collect(java.util.stream.Collectors.joining(","));
        var headers = new StompHeaders();
        headers.setDestination("/app/sightings");
        headers.setContentType(MimeTypeUtils.APPLICATION_JSON);
        client.session().send(headers, ("{\"lat\":" + lat + ",\"lng\":" + lng + ",\"acc\":" + acc
                + ",\"beacons\":[" + beaconsJson + "]}").getBytes(StandardCharsets.UTF_8));
    }

    private static String next(BlockingQueue<String> frames) throws InterruptedException {
        var frame = frames.poll(5, TimeUnit.SECONDS);
        assertThat(frame).as("frame within 5 s").isNotNull();
        return frame;
    }

    private static WebSocketStompClient stompClient() {
        var stomp = new WebSocketStompClient(new StandardWebSocketClient());
        stomp.setDefaultHeartbeat(new long[] {0, 0});
        return stomp;
    }
}
