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
    // Test users stand a few metres from the centre of a known H3 cell: Stage A's, or one 120 m east of it.
    private static final double STAGE_A_LAT = 43.963632;
    private static final double STAGE_A_LNG = 28.641041;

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
    FestivalArea area;

    @Autowired
    Clock clock;

    private String stageA;

    private record TestUser(String id, String token) {
    }

    @BeforeEach
    void startEmpty() {
        redis.delete(List.of(FestivalStore.CELLS, FestivalStore.SEEN, FestivalStore.HEATMAP, FestivalStore.LOCK));
        stageA = area.cellOf(STAGE_A_LAT, STAGE_A_LNG);
    }

    @Test
    void onlyCellsWithAtLeastThreePeopleAreShown() throws Exception {
        record("a1", stageA, -4, 4);
        record("a2", stageA, 0, 0);
        record("a3", stageA, 4, -4);
        // Two people only
        var east = area.cellOf(STAGE_A_LAT, STAGE_A_LNG + 120 / 80_140.0);
        assertThat(east).isNotEqualTo(stageA);
        record("b1", east, -3, 3);
        record("b2", east, 3, -3);

        worker.recompute();

        var centre = area.centreOf(stageA);
        as(newUser(), get("/festival/heatmap")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].h3").value(stageA))
                .andExpect(jsonPath("$.data[0].people").value(3))
                .andExpect(jsonPath("$.data[0].lat").value(closeTo(centre.lat(), 1e-6)))
                .andExpect(jsonPath("$.data[0].lng").value(closeTo(centre.lng(), 1e-6)));
    }

    @Test
    void positionsOlderThanTheWindowAreDroppedAndNotCounted() throws Exception {
        record("fresh1", stageA, 0, 0);
        record("fresh2", stageA, 0, 0);
        store.record("stale", at(stageA, 0, 0, clock.instant().minus(Duration.ofMinutes(6))));

        worker.recompute();

        as(newUser(), get("/festival/heatmap")).andExpect(jsonPath("$.data.length()").value(0));
        assertThat(redis.opsForHash().hasKey(FestivalStore.CELLS, "stale")).isFalse();
        assertThat(redis.opsForZSet().zCard(FestivalStore.SEEN)).isEqualTo(2);
    }

    @Test
    void positionsOutsideTheFestivalAreIgnored() {
        // West of the fence
        store.record("outside", new Member.Location(43.964127, 28.637000, null, null, clock.instant()));

        assertThat(redis.opsForHash().size(FestivalStore.CELLS)).isZero();
    }

    @Test
    void locationsSentByPhonesAreCounted() throws Exception {
        for (int i = 0; i < 3; i++) {
            var position = at(stageA, 0, 0, clock.instant());
            locations.ingest("phone" + i, new LocationMessage(position.lat(), position.lng(), 5.0, 80));
        }

        worker.recompute();

        as(newUser(), get("/festival/heatmap")).andExpect(jsonPath("$.data[0].people").value(3));
    }

    @Test
    void deletingTheAccountRemovesTheUserFromTheHeatmap() throws Exception {
        var user = newUser();
        record(user.id(), stageA, 0, 0);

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

    private void record(String userId, String cell, double eastMetres, double northMetres) {
        store.record(userId, at(cell, eastMetres, northMetres, clock.instant()));
    }

    /** A position the given metres east and north of the cell's centre; a few metres keeps it in the cell. */
    private Member.Location at(String cell, double eastMetres, double northMetres, Instant time) {
        var centre = area.centreOf(cell);
        return new Member.Location(centre.lat() + northMetres / 111_132.0, centre.lng() + eastMetres / 80_140.0,
                null, null, time);
    }

    private TestUser newUser() {
        var id = UUID.randomUUID().toString();
        var username = "user_" + id.substring(0, 8);
        var user = User.builder().id(id).username(username).email(username + "@example.com").passwordHash("unused")
                .status(UserStatus.PENDING).locale("en").createdAt(Instant.now()).build();
        userStore.createPending(user, Duration.ofHours(1));
        userStore.activate(user, Instant.now());
        return new TestUser(id, accessTokens.issue(user.withStatus(UserStatus.ACTIVE), UUID.randomUUID().toString()));
    }

    private ResultActions as(TestUser user, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + user.token()));
    }
}
