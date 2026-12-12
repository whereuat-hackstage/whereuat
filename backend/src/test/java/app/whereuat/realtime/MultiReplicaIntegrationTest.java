package app.whereuat.realtime;

import app.whereuat.WhereuatBackendApplication;
import app.whereuat.auth.AccessTokenService;
import app.whereuat.auth.SessionsRevokedEvent;
import app.whereuat.common.RedisClusterContainer;
import app.whereuat.group.GroupService;
import app.whereuat.user.User;
import app.whereuat.user.UserStatus;
import app.whereuat.user.UserStore;
import com.jayway.jsonpath.JsonPath;
import io.lettuce.core.RedisClient;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.Principal;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Two backend replicas (two application contexts on their own ports) sharing one Redis in cluster mode, with sharded
 * pub/sub as on Azure:
 * a client on each replica must see what happens on the other (design §8.2–§8.5).
 */
@Testcontainers
class MultiReplicaIntegrationTest {

    /** Cluster mode with sharded pub/sub, as on Azure Managed Redis (OSS cluster policy). */
    @Container
    static final RedisClusterContainer REDIS = new RedisClusterContainer();

    static Replica one;
    static Replica two;

    private final WebSocketStompClient client = stompClient();

    private record Replica(ConfigurableApplicationContext context, int port) {
        <T> T bean(Class<T> type) {
            return context.getBean(type);
        }

        double counter(String name) {
            return bean(MeterRegistry.class).counter(name).count();
        }
    }

    private record TestUser(String id, String token) {
    }

    /** A connected client: its {@code /user/queue/locations} frames and ERROR frames. */
    private record Client(StompSession session, BlockingQueue<String> locations, BlockingQueue<String> errors) {
    }

    @BeforeAll
    static void startReplicas() throws Exception {
        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        var keys = generator.generateKeyPair();
        // Both replicas must accept each other's tokens, as in production.
        Map<String, Object> properties = Map.of(
                "server.port", "0",
                "spring.docker.compose.enabled", "false",
                "spring.data.redis.cluster.nodes", REDIS.node(),
                "whereuat.auth.code-secret", "test-secret",
                "whereuat.auth.jwt.private-key", pem("PRIVATE KEY", keys.getPrivate().getEncoded()),
                "whereuat.auth.jwt.public-key", pem("PUBLIC KEY", keys.getPublic().getEncoded()),
                "whereuat.email.mode", "log",
                "whereuat.realtime.sharded-pubsub", "true");
        one = start(properties);
        two = start(properties);
    }

    @AfterAll
    static void stopReplicas() {
        if (one != null) {
            one.context().close();
        }
        if (two != null) {
            two.context().close();
        }
    }

    @Test
    void aWatcherSeesAMemberMoveWhoIsConnectedToAnotherReplica() throws Exception {
        var alice = newUser();
        var bob = newUser();
        var groupId = groupOf(alice, bob);
        var aliceClient = connect(one, alice);
        watch(aliceClient, groupId);
        awaitWatched(two, groupId);

        // Bob only sends; he hasn't opened the map.
        sendLocation(connect(two, bob), "{\"lat\":44.4268,\"lng\":26.1025,\"bat\":50}");

        var frame = next(aliceClient.locations());
        assertThat(JsonPath.<String>read(frame, "$[0].userId")).isEqualTo(bob.id());
        assertThat(JsonPath.<List<String>>read(frame, "$[0].groupIds")).containsExactly(groupId);
        assertThat(JsonPath.<Double>read(frame, "$[0].lat")).isEqualTo(44.4268);
        assertThat(JsonPath.<Integer>read(frame, "$[0].bat")).isEqualTo(50);
    }

    @Test
    void locationsForGroupsNobodyWatchesAreNotPublished() throws Exception {
        var alice = newUser();
        var bob = newUser();
        groupOf(alice, bob);
        var published = two.counter("whereuat.location.published");
        var unwatched = two.counter("whereuat.location.unwatched");

        sendLocation(connect(two, bob), "{\"lat\":1,\"lng\":2}");

        await(() -> two.counter("whereuat.location.unwatched") == unwatched + 1);
        assertThat(two.counter("whereuat.location.published")).isEqualTo(published);
    }

    @Test
    void aReplicaListensToAGroupChannelOnlyWhileOneOfItsClientsWatchesIt() throws Exception {
        var alice = newUser();
        var bob = newUser();
        var groupId = groupOf(alice, bob);
        var aliceClient = connect(one, alice);
        var bobClient = connect(one, bob);

        watch(aliceClient, groupId);
        watch(bobClient, groupId);
        assertThat(channelSubscribers(groupId)).as("one subscription per replica, not per watcher").isEqualTo(1);
        awaitWatched(two, groupId);

        aliceClient.session().disconnect();
        bobClient.session().disconnect();
        await(() -> channelSubscribers(groupId) == 0);
        await(() -> !two.bean(WatchRegistry.class).isWatched(groupId));
    }

    @Test
    void groupEventsReachWatchersOnOtherReplicas() throws Exception {
        var alice = newUser();
        var bob = newUser();
        var carol = newUser();
        var groupId = groupOf(alice, bob);
        var aliceClient = connect(one, alice);
        var aliceTopic = subscribe(aliceClient.session(), "/topic/group." + groupId);
        next(aliceClient.locations());
        awaitWatched(two, groupId);
        var groups = two.bean(GroupService.class);

        groups.join(carol.id(), groups.details(groupId, alice.id()).group().joinCode());
        assertThat(nextEvent(aliceTopic, "member.joined")).contains(carol.id());

        groups.rotateJoinCode(groupId, alice.id());
        assertThat(nextEvent(aliceTopic, "group.joinCodeRotated")).contains(groupId);

        groups.removeMember(groupId, alice.id(), bob.id());
        assertThat(nextEvent(aliceTopic, "member.left")).contains(bob.id());
    }

    @Test
    void afterLeavingThroughOneReplicaTheOtherNoLongerPublishesTheirLocationToTheGroup() throws Exception {
        var alice = newUser();
        var bob = newUser();
        var groupId = groupOf(alice, bob);
        var aliceClient = connect(one, alice);
        watch(aliceClient, groupId);
        awaitWatched(two, groupId);
        var cacheOnTwo = two.bean(MembershipCache.class);
        assertThat(cacheOnTwo.isMember(bob.id(), groupId)).as("cached on replica two").isTrue();

        one.bean(GroupService.class).removeMember(groupId, bob.id(), bob.id());
        await(() -> !cacheOnTwo.isMember(bob.id(), groupId));
        sendLocation(connect(two, bob), "{\"lat\":1,\"lng\":2}");

        assertThat(aliceClient.locations().poll(1500, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void presenceIsSharedBetweenReplicas() throws Exception {
        var alice = newUser();
        var bob = newUser();
        var groupId = groupOf(alice, bob);
        var aliceClient = connect(one, alice);
        var aliceTopic = subscribe(aliceClient.session(), "/topic/group." + groupId);
        next(aliceClient.locations());
        awaitWatched(two, groupId);

        var bobClient = connect(two, bob);
        assertThat(nextEvent(aliceTopic, "member.online")).contains(bob.id());
        redis().opsForHash().putAll("loc:" + bob.id(), Map.of("lat", "1.0", "lng", "2.0", "ts", "1797066000"));
        var snapshot = watch(connect(one, alice), groupId);
        assertThat(JsonPath.<List<Boolean>>read(snapshot, "$[*].online")).containsExactly(true);

        bobClient.session().disconnect();
        assertThat(nextEvent(aliceTopic, "member.offline")).contains(bob.id());
        assertThat(redis().hasKey("presence:" + bob.id())).isFalse();
    }

    @Test
    void aUserConnectedThroughBothReplicasStaysOnlineUntilTheLastSessionCloses() throws Exception {
        var alice = newUser();
        var bob = newUser();
        var groupId = groupOf(alice, bob);
        var aliceClient = connect(one, alice);
        var aliceTopic = subscribe(aliceClient.session(), "/topic/group." + groupId);
        next(aliceClient.locations());
        awaitWatched(two, groupId);

        // A reconnect: the new socket is on replica two before replica one closes the old one.
        var oldSession = connect(one, bob);
        var newSession = connect(two, bob);
        oldSession.session().disconnect();

        assertThat(aliceTopic.poll(1, TimeUnit.SECONDS)).as("only the first online event").contains("member.online");
        assertThat(aliceTopic.poll(1, TimeUnit.SECONDS)).as("no offline event").isNull();
        assertThat(redis().hasKey("presence:" + bob.id())).isTrue();

        newSession.session().disconnect();
        assertThat(nextEvent(aliceTopic, "member.offline")).contains(bob.id());
    }

    @Test
    void presenceComesBackAfterItExpiredDuringARedisOutage() throws Exception {
        var alice = newUser();
        var bob = newUser();
        var groupId = groupOf(alice, bob);
        var aliceClient = connect(one, alice);
        var aliceTopic = subscribe(aliceClient.session(), "/topic/group." + groupId);
        next(aliceClient.locations());
        connect(one, bob);
        nextEvent(aliceTopic, "member.online");

        // What an outage longer than the TTL leaves behind: the field is gone while Bob is still connected.
        redis().delete("presence:" + bob.id());
        one.bean(Presence.class).refresh();

        assertThat(redis().hasKey("presence:" + bob.id())).isTrue();
        assertThat(nextEvent(aliceTopic, "member.online")).contains(bob.id());
    }

    @Test
    void aRepeatedDisconnectEventDoesNotEndTheUsersOtherSession() {
        var bob = newUser();
        var presence = one.bean(Presence.class);
        Principal principal = bob::id;

        presence.onConnected(new SessionConnectedEvent(this, stompMessage("s1"), principal));
        presence.onConnected(new SessionConnectedEvent(this, stompMessage("s2"), principal));
        // Spring may publish SessionDisconnectEvent more than once for a session.
        presence.onDisconnect(new SessionDisconnectEvent(this, stompMessage("s1"), "s1", CloseStatus.NORMAL, principal));
        presence.onDisconnect(new SessionDisconnectEvent(this, stompMessage("s1"), "s1", CloseStatus.NORMAL, principal));
        assertThat(redis().hasKey("presence:" + bob.id())).isTrue();

        presence.onDisconnect(new SessionDisconnectEvent(this, stompMessage("s2"), "s2", CloseStatus.NORMAL, principal));
        assertThat(redis().hasKey("presence:" + bob.id())).isFalse();
    }

    private static Message<byte[]> stompMessage(String sessionId) {
        var accessor = SimpMessageHeaderAccessor.create();
        accessor.setSessionId(sessionId);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    private static WebSocketStompClient stompClient() {
        var stomp = new WebSocketStompClient(new StandardWebSocketClient());
        stomp.setDefaultHeartbeat(new long[] {0, 0});
        return stomp;
    }

    @Test
    void aRemovedMemberStopsWatchingTheGroupOnEveryReplica() throws Exception {
        var alice = newUser();
        var bob = newUser();
        var groupId = groupOf(alice, bob);
        var bobClient = connect(one, bob);
        var bobEvents = subscribe(bobClient.session(), "/user/queue/events");
        var bobTopic = subscribe(bobClient.session(), "/topic/group." + groupId);
        next(bobClient.locations());
        awaitWatched(two, groupId);

        // The owner removes Bob through the other replica.
        two.bean(GroupService.class).removeMember(groupId, alice.id(), bob.id());

        assertThat(JsonPath.<String>read(next(bobEvents), "$.type")).isEqualTo("group.removed");
        await(() -> !one.bean(WatchRegistry.class).isWatched(groupId));
        sendLocation(connect(two, alice), "{\"lat\":1,\"lng\":2}");
        two.bean(GroupService.class).rotateJoinCode(groupId, alice.id());
        assertThat(bobClient.locations().poll(1500, TimeUnit.MILLISECONDS)).as("no locations after removal").isNull();
        assertThat(bobTopic).noneMatch(frame -> frame.contains("joinCodeRotated"));
    }

    @Test
    void endedSessionsCloseTheUsersSocketsOnEveryReplica() throws Exception {
        var alice = newUser();
        var bob = newUser();
        var aliceOnOne = connect(one, alice);
        var aliceOnTwo = connect(two, alice);
        var bobOnOne = connect(one, bob);

        // Logout, password reset and account deletion publish this (AuthFlowIntegrationTest).
        two.context().publishEvent(SessionsRevokedEvent.all(alice.id()));

        await(() -> !aliceOnOne.session().isConnected() && !aliceOnTwo.session().isConnected());
        assertThat(bobOnOne.session().isConnected()).isTrue();
    }

    private static Replica start(Map<String, Object> properties) {
        // As arguments: default properties would lose against the placeholders in application.yaml.
        var args = properties.entrySet().stream().map(entry -> "--" + entry.getKey() + "=" + entry.getValue())
                .toArray(String[]::new);
        var context = new SpringApplicationBuilder(WhereuatBackendApplication.class).run(args);
        return new Replica(context, Integer.parseInt(context.getEnvironment().getProperty("local.server.port")));
    }

    private static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder().encodeToString(der) + "\n-----END " + type
                + "-----\n";
    }

    private static StringRedisTemplate redis() {
        return one.bean(StringRedisTemplate.class);
    }

    private static long channelSubscribers(String groupId) {
        var client = RedisClient.create("redis://" + REDIS.node());
        try (var connection = client.connect()) {
            return connection.sync().pubsubShardNumsub(GroupChannel.of(groupId)).get(GroupChannel.of(groupId));
        } finally {
            client.shutdown();
        }
    }

    private static void awaitWatched(Replica replica, String groupId) throws InterruptedException {
        await(() -> replica.bean(WatchRegistry.class).isWatched(groupId));
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        var deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("condition within 5 s").isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    private TestUser newUser() {
        var id = UUID.randomUUID().toString();
        var username = "user_" + id.substring(0, 8);
        var user = User.builder().id(id).username(username).email(username + "@example.com").passwordHash("unused")
                .status(UserStatus.PENDING).locale("en").createdAt(Instant.now()).build();
        var users = one.bean(UserStore.class);
        users.createPending(user, Duration.ofHours(1));
        users.activate(user, Instant.now());
        return new TestUser(id, one.bean(AccessTokenService.class).issue(user.withStatus(UserStatus.ACTIVE), UUID.randomUUID().toString()));
    }

    private String groupOf(TestUser owner, TestUser member) {
        var groups = one.bean(GroupService.class);
        var group = groups.create(owner.id(), "Crew");
        groups.join(member.id(), group.joinCode());
        return group.id();
    }

    private Client connect(Replica replica, TestUser user) throws Exception {
        var errors = new LinkedBlockingQueue<String>();
        var headers = new StompHeaders();
        headers.add("Authorization", "Bearer " + user.token());
        var session = client.connectAsync("ws://localhost:" + replica.port() + "/ws", new WebSocketHttpHeaders(),
                headers, new StompSessionHandlerAdapter() {
                    @Override
                    public Type getPayloadType(StompHeaders frameHeaders) {
                        return byte[].class;
                    }

                    @Override
                    public void handleFrame(StompHeaders frameHeaders, Object payload) {
                        errors.add(String.valueOf(frameHeaders.getFirst("message")));
                    }
                }).get(5, TimeUnit.SECONDS);
        return new Client(session, subscribe(session, "/user/queue/locations"), errors);
    }

    /** Opens the group's map and returns the snapshot frame. */
    private static String watch(Client client, String groupId) throws InterruptedException {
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

    private static String next(BlockingQueue<String> frames) throws InterruptedException {
        var frame = frames.poll(5, TimeUnit.SECONDS);
        assertThat(frame).as("frame within 5 s").isNotNull();
        return frame;
    }

    /** The next event of the given type, skipping others (e.g. presence changes of the test's own clients). */
    private static String nextEvent(BlockingQueue<String> topic, String type) throws InterruptedException {
        while (true) {
            var frame = next(topic);
            if (JsonPath.<String>read(frame, "$.type").equals(type)) {
                return frame;
            }
        }
    }
}
