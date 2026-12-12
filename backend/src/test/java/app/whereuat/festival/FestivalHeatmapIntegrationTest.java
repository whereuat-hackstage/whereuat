package app.whereuat.festival;

import app.whereuat.auth.AccessTokenService;
import app.whereuat.group.Member;
import app.whereuat.location.LocationMessage;
import app.whereuat.location.LocationService;
import app.whereuat.user.User;
import app.whereuat.user.UserStatus;
import app.whereuat.user.UserStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.closeTo;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Festival heatmap against a real Redis. The test recomputes on demand instead of waiting for the worker. */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "whereuat.auth.code-secret=test-secret",
        "whereuat.auth.jwt.allow-ephemeral-key=true",
        "whereuat.email.mode=log",
        // Keeps the background worker from recomputing during a test.
        "whereuat.festival.interval=1h"
})
class FestivalHeatmapIntegrationTest {
    // Corner A of the model, the grid origin; metres per degree as in the 3D export.
    private static final double ORIGIN_LAT = 43.964127;
    private static final double ORIGIN_LNG = 28.639494;

    @Container
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8").withExposedPorts(6379);

    @Autowired
    MockMvc mvc;

    @Autowired
    UserStore userStore;

    @Autowired
    AccessTokenService accessTokens;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    FestivalStore store;

    @Autowired
    HeatmapWorker worker;

    @Autowired
    LocationService locations;

    @Autowired
    Clock clock;

    private record TestUser(String id, String token) {
    }

    @BeforeEach
    void startEmpty() {
        redis.delete(List.of(FestivalStore.CELLS, FestivalStore.SEEN, FestivalStore.HEATMAP, FestivalStore.LOCK));
    }

    @Test
    void onlyCellsWithAtLeastThreePeopleAreShown() throws Exception {
        // Cell (4, -2), centre 135 m east and 45 m south of corner A: near Stage A
        record("a1", 131, -41);
        record("a2", 135, -45);
        record("a3", 139, -49);
        // Cell (12, -2): two people only
        record("b1", 371, -41);
        record("b2", 379, -49);

        worker.recompute();

        as(newUser(), get("/festival/heatmap")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].people").value(3))
                .andExpect(jsonPath("$.data[0].lat").value(closeTo(ORIGIN_LAT - 45 / 111_132.0, 1e-6)))
                .andExpect(jsonPath("$.data[0].lng").value(closeTo(ORIGIN_LNG + 135 / 80_140.0, 1e-6)));
    }

    @Test
    void positionsOlderThanTheWindowAreDroppedAndNotCounted() throws Exception {
        record("fresh1", 135, -45);
        record("fresh2", 135, -45);
        store.record("stale", at(135, -45, clock.instant().minus(Duration.ofMinutes(6))));

        worker.recompute();

        as(newUser(), get("/festival/heatmap")).andExpect(jsonPath("$.data.length()").value(0));
        assertThat(redis.opsForHash().hasKey(FestivalStore.CELLS, "stale")).isFalse();
        assertThat(redis.opsForZSet().zCard(FestivalStore.SEEN)).isEqualTo(2);
    }

    @Test
    void positionsOutsideTheFestivalAreIgnored() {
        record("outside", -200, 0);

        assertThat(redis.opsForHash().size(FestivalStore.CELLS)).isZero();
    }

    @Test
    void locationsSentByPhonesAreCounted() throws Exception {
        for (int i = 0; i < 3; i++) {
            var position = at(135, -45, clock.instant());
            locations.ingest("phone" + i, new LocationMessage(position.lat(), position.lng(), 5.0, 80));
        }

        worker.recompute();

        as(newUser(), get("/festival/heatmap")).andExpect(jsonPath("$.data[0].people").value(3));
    }

    @Test
    void deletingTheAccountRemovesTheUserFromTheHeatmap() throws Exception {
        var user = newUser();
        record(user.id(), 135, -45);

        as(user, delete("/me")).andExpect(status().isOk());

        assertThat(redis.opsForHash().hasKey(FestivalStore.CELLS, user.id())).isFalse();
        assertThat(redis.opsForZSet().score(FestivalStore.SEEN, user.id())).isNull();
    }

    @Test
    void theHeatmapNeedsATokenAndIsEmptyBeforeTheFirstRun() throws Exception {
        mvc.perform(get("/festival/heatmap")).andExpect(status().isUnauthorized());
        as(newUser(), get("/festival/heatmap")).andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void onlyOneReplicaComputesPerInterval() {
        assertThat(worker.runIfLeader()).isTrue();
        assertThat(worker.runIfLeader()).isFalse();
        assertThat(redis.hasKey(FestivalStore.HEATMAP)).isTrue();
    }

    private void record(String userId, double eastMetres, double northMetres) {
        store.record(userId, at(eastMetres, northMetres, clock.instant()));
    }

    private static Member.Location at(double eastMetres, double northMetres, Instant time) {
        return new Member.Location(ORIGIN_LAT + northMetres / 111_132.0, ORIGIN_LNG + eastMetres / 80_140.0, null,
                null, time);
    }

    private TestUser newUser() {
        var id = UUID.randomUUID().toString();
        var username = "user_" + id.substring(0, 8);
        var user = User.builder().id(id).username(username).email(username + "@example.com").passwordHash("unused")
                .status(UserStatus.PENDING).locale("en").createdAt(Instant.now()).build();
        userStore.createPending(user, Duration.ofHours(1));
        userStore.activate(user, Instant.now());
        return new TestUser(id, accessTokens.issue(user.withStatus(UserStatus.ACTIVE)));
    }

    private ResultActions as(TestUser user, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + user.token()));
    }
}
