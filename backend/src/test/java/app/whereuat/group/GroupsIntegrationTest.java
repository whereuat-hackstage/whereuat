package app.whereuat.group;

import app.whereuat.auth.AccessTokenService;
import app.whereuat.user.User;
import app.whereuat.user.UserStatus;
import app.whereuat.user.UserStore;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Groups API against a real Redis. Users are created directly in the store; auth itself is covered elsewhere. */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "whereuat.auth.code-secret=test-secret",
        "whereuat.auth.jwt.allow-ephemeral-key=true",
        "whereuat.email.mode=log",
        "whereuat.groups.max-members=3",
        "whereuat.groups.joins-per-minute=1000"
})
class GroupsIntegrationTest {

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
    GroupStore groupStore;

    private record TestUser(String id, String username, String token) {
    }

    private record CreatedGroup(String id, String joinCode) {
    }

    @Test
    void aCreatedGroupListsItsOwnerAsTheOnlyMemberWithTheirLatestLocation() throws Exception {
        var owner = newUser();
        var group = createGroup(owner, "Festival crew");
        redis.opsForHash().putAll("loc:" + owner.id(), Map.of("lat", "44.4268", "lng", "26.1025", "ts", "1797066000"));

        as(owner, get("/me/groups")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(group.id()))
                .andExpect(jsonPath("$.data[0].memberCount").value(1));
        assertThat(group.joinCode()).hasSize(16);

        as(owner, get("/groups/" + group.id())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ownerId").value(owner.id()))
                .andExpect(jsonPath("$.data.members.length()").value(1))
                .andExpect(jsonPath("$.data.members[0].username").value(owner.username()))
                .andExpect(jsonPath("$.data.members[0].location.lat").value(44.4268));
    }

    @Test
    void joiningTwiceWithTheSameCodeIsANoOp() throws Exception {
        var owner = newUser();
        var member = newUser();
        var group = createGroup(owner, "Crew");

        join(member, group.joinCode()).andExpect(status().isOk()).andExpect(jsonPath("$.data.memberCount").value(2));
        join(member, group.joinCode()).andExpect(status().isOk()).andExpect(jsonPath("$.data.memberCount").value(2));
        as(member, get("/me/groups")).andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void unknownJoinCodesAndNonMembersGetNotFound() throws Exception {
        var owner = newUser();
        var stranger = newUser();
        var group = createGroup(owner, "Private");

        join(stranger, "doesNotExist0000").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("JOIN_CODE_NOT_FOUND"));
        as(stranger, get("/groups/" + group.id())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("GROUP_NOT_FOUND"));
    }

    @Test
    void aFullGroupRejectsJoinsWithoutTouchingTheUsersIndex() throws Exception {
        var group = createGroup(newUser(), "Small");
        join(newUser(), group.joinCode()).andExpect(status().isOk());
        join(newUser(), group.joinCode()).andExpect(status().isOk());

        var late = newUser();
        join(late, group.joinCode()).andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("GROUP_FULL"));
        assertThat(redis.opsForSet().size("user:" + late.id() + ":groups")).isZero();
    }

    @Test
    void aUserCanBeInAtMostTenGroups() throws Exception {
        var user = newUser();
        for (int i = 0; i < 10; i++) {
            createGroup(user, "Group " + i);
        }
        createGroupRequest(user, "Eleventh").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("GROUP_LIMIT_REACHED"));
        join(user, createGroup(newUser(), "Other").joinCode()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("GROUP_LIMIT_REACHED"));
        as(user, get("/me/groups")).andExpect(jsonPath("$.data.length()").value(10));
    }

    @Test
    void concurrentJoinsNeverExceedTheGroupCap() throws Exception {
        var group = createGroup(newUser(), "Race");
        var joiners = IntStream.range(0, 10).mapToObj(i -> newUser()).toList();

        var statuses = inParallel(joiners, user -> join(user, group.joinCode()).andReturn().getResponse().getStatus());

        assertThat(statuses).filteredOn(code -> code == 200).hasSize(2);
        assertThat(redis.opsForZSet().zCard("group:{" + group.id() + "}:members")).isEqualTo(3);
        var indexed = joiners.stream()
                .filter(user -> Boolean.TRUE.equals(redis.opsForSet().isMember("user:" + user.id() + ":groups", group.id())))
                .count();
        assertThat(indexed).isEqualTo(2);
    }

    @Test
    void concurrentJoinsNeverExceedThePerUserLimit() throws Exception {
        var user = newUser();
        for (int i = 0; i < 8; i++) {
            createGroup(user, "Mine " + i);
        }
        var codes = IntStream.range(0, 5).mapToObj(i -> createGroup(newUser(), "Theirs " + i).joinCode()).toList();

        var statuses = inParallel(codes, code -> join(user, code).andReturn().getResponse().getStatus());

        assertThat(statuses).filteredOn(code -> code == 200).hasSize(2);
        assertThat(redis.opsForSet().size("user:" + user.id() + ":groups")).isEqualTo(10);
    }

    @Test
    void aJoinCannotUseACodeThatWasRotatedAfterItWasLookedUp() throws Exception {
        var owner = newUser();
        var joiner = newUser();
        var group = createGroup(owner, "Rotating race");
        // The join looked the old code up just before the owner rotated it.
        var groupId = groupStore.findGroupIdByJoinCode(group.joinCode()).orElseThrow();
        var newCode = read(as(owner, post("/groups/" + groupId + "/join-code")), "$.data.joinCode");

        assertThat(groupStore.addMember(groupId, group.joinCode(), joiner.id(), Instant.now(), 50))
                .isEqualTo(GroupStore.JoinResult.GROUP_NOT_FOUND);
        assertThat(groupStore.addMember(groupId, newCode, joiner.id(), Instant.now(), 50))
                .isEqualTo(GroupStore.JoinResult.JOINED);
    }

    /**
     * Join and leave each write the user's index and the group's member set (different cluster slots), so both
     * must wait while another replica is changing the same user's memberships; otherwise they can interleave and
     * leave the two out of sync.
     */
    @Test
    void joinAndLeaveWaitForTheSameUsersMembershipChangeInProgress() throws Exception {
        var group = createGroup(newUser(), "Locked");
        var user = newUser();

        holdMembershipLock(user, Duration.ofMillis(300));
        var joinStarted = System.nanoTime();
        join(user, group.joinCode()).andExpect(status().isOk());
        assertThat(Duration.ofNanos(System.nanoTime() - joinStarted)).isGreaterThanOrEqualTo(Duration.ofMillis(250));

        holdMembershipLock(user, Duration.ofMillis(300));
        var leaveStarted = System.nanoTime();
        leave(user, group.id(), user.id()).andExpect(status().isOk());
        assertThat(Duration.ofNanos(System.nanoTime() - leaveStarted)).isGreaterThanOrEqualTo(Duration.ofMillis(250));

        assertThat(redis.opsForSet().isMember("user:" + user.id() + ":groups", group.id())).isFalse();
    }

    @Test
    void whenTheOwnerLeavesTheLongestStandingMemberTakesOver() throws Exception {
        var owner = newUser();
        var first = newUser();
        var second = newUser();
        var group = createGroup(owner, "Handover");
        join(first, group.joinCode()).andExpect(status().isOk());
        join(second, group.joinCode()).andExpect(status().isOk());

        leave(owner, group.id(), owner.id()).andExpect(status().isOk());

        as(first, get("/groups/" + group.id())).andExpect(jsonPath("$.data.ownerId").value(first.id()))
                .andExpect(jsonPath("$.data.members.length()").value(2));
        as(owner, get("/me/groups")).andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void whenTheLastMemberLeavesTheGroupAndItsCodeAreDeleted() throws Exception {
        var owner = newUser();
        var group = createGroup(owner, "Solo");

        leave(owner, group.id(), owner.id()).andExpect(status().isOk());

        assertThat(redis.hasKey("group:{" + group.id() + "}")).isFalse();
        assertThat(redis.hasKey("joincode:" + group.joinCode())).isFalse();
        join(newUser(), group.joinCode()).andExpect(status().isNotFound());
    }

    @Test
    void onlyTheOwnerCanRemoveOtherMembers() throws Exception {
        var owner = newUser();
        var member = newUser();
        var other = newUser();
        var group = createGroup(owner, "Moderated");
        join(member, group.joinCode()).andExpect(status().isOk());
        join(other, group.joinCode()).andExpect(status().isOk());

        leave(member, group.id(), other.id()).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("NOT_GROUP_OWNER"));
        leave(owner, group.id(), other.id()).andExpect(status().isOk());
        leave(owner, group.id(), other.id()).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("MEMBER_NOT_FOUND"));

        as(other, get("/me/groups")).andExpect(jsonPath("$.data.length()").value(0));
        as(other, get("/groups/" + group.id())).andExpect(status().isNotFound());
    }

    @Test
    void rotatingTheJoinCodeIsOwnerOnlyAndInvalidatesTheOldCode() throws Exception {
        var owner = newUser();
        var member = newUser();
        var group = createGroup(owner, "Rotating");
        join(member, group.joinCode()).andExpect(status().isOk());

        as(member, post("/groups/" + group.id() + "/join-code")).andExpect(status().isForbidden());
        var newCode = read(as(owner, post("/groups/" + group.id() + "/join-code")).andExpect(status().isOk()),
                "$.data.joinCode");

        assertThat(newCode).isNotEqualTo(group.joinCode());
        join(newUser(), group.joinCode()).andExpect(status().isNotFound());
        join(newUser(), newCode).andExpect(status().isOk());
    }

    @Test
    void deletingAnAccountLeavesAllItsGroups() throws Exception {
        var owner = newUser();
        var member = newUser();
        var shared = createGroup(owner, "Shared");
        var solo = createGroup(owner, "Solo");
        join(member, shared.joinCode()).andExpect(status().isOk());

        as(owner, delete("/me")).andExpect(status().isOk());

        as(member, get("/groups/" + shared.id())).andExpect(jsonPath("$.data.ownerId").value(member.id()))
                .andExpect(jsonPath("$.data.members.length()").value(1));
        assertThat(redis.hasKey("group:{" + solo.id() + "}")).isFalse();
        assertThat(redis.hasKey("user:" + owner.id() + ":groups")).isFalse();
    }

    /** Simulates another replica in the middle of changing this user's memberships. */
    private void holdMembershipLock(TestUser user, Duration duration) {
        redis.opsForValue().set("lock:membership:" + user.id(), "another-replica", duration);
    }

    private TestUser newUser() {
        var id = UUID.randomUUID().toString();
        var username = "user_" + id.substring(0, 8);
        var user = User.builder().id(id).username(username).email(username + "@example.com").passwordHash("unused")
                .status(UserStatus.PENDING).locale("en").createdAt(Instant.now()).build();
        userStore.createPending(user, Duration.ofHours(1));
        userStore.activate(user, Instant.now());
        return new TestUser(id, username, accessTokens.issue(user.withStatus(UserStatus.ACTIVE), UUID.randomUUID().toString()));
    }

    private CreatedGroup createGroup(TestUser owner, String name) {
        try {
            var result = createGroupRequest(owner, name).andExpect(status().isCreated());
            return new CreatedGroup(read(result, "$.data.id"), read(result, "$.data.joinCode"));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private ResultActions createGroupRequest(TestUser owner, String name) throws Exception {
        return as(owner, post("/groups").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"%s\"}".formatted(name)));
    }

    private ResultActions join(TestUser user, String joinCode) throws Exception {
        return as(user, post("/groups/join/" + joinCode));
    }

    private ResultActions leave(TestUser requester, String groupId, String userId) throws Exception {
        return as(requester, delete("/groups/" + groupId + "/members/" + userId));
    }

    private ResultActions as(TestUser user, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + user.token()));
    }

    private static String read(ResultActions result, String path) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), path);
    }

    /** Runs the task for every input at the same time and returns the results in input order. */
    private static <I, T> List<T> inParallel(List<I> inputs, ThrowingFunction<I, T> task) throws Exception {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = inputs.stream().map(input -> executor.submit((Callable<T>) () -> {
                start.await();
                return task.apply(input);
            })).toList();
            start.countDown();
            var results = new ArrayList<T>(inputs.size());
            for (var future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    @FunctionalInterface
    private interface ThrowingFunction<I, T> {
        T apply(I input) throws Exception;
    }
}
