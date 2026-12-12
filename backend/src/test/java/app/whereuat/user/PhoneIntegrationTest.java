package app.whereuat.user;

import app.whereuat.auth.AccessTokenService;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Phone number for location by SMS: set and cleared via {@code /me/phone}, shown to members of a shared group. */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "whereuat.auth.code-secret=test-secret",
        "whereuat.auth.jwt.allow-ephemeral-key=true",
        "whereuat.email.mode=log"
})
class PhoneIntegrationTest {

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

    private record TestUser(String id, String token) {
    }

    @Test
    void aPhoneIsStoredInE164AndShownInTheProfile() throws Exception {
        var user = newUser();

        setPhone(user, "+40 712-345 678").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.phone").value("+40712345678"));
        as(user, get("/me")).andExpect(jsonPath("$.data.phone").value("+40712345678"));
        assertThat(redis.opsForHash().get("user:" + user.id(), "phone")).isEqualTo("+40712345678");

        setPhone(user, "0049 (151) 2345.6789").andExpect(jsonPath("$.data.phone").value("+4915123456789"));
    }

    @Test
    void numbersThatAreNotInternationalAreRejected() throws Exception {
        var user = newUser();
        setPhone(user, "+40712345678");

        for (var phone : new String[] {"0712345678", "+0712345678", "+40 712", "+40712345678901234", "+40abc45678", ""}) {
            setPhone(user, phone).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("INVALID_PHONE"));
        }
        as(user, put("/me/phone").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("INVALID_PHONE"));
        as(user, get("/me")).andExpect(jsonPath("$.data.phone").value("+40712345678"));
    }

    @Test
    void groupMembersSeeTheNumberUntilItIsRemoved() throws Exception {
        var owner = newUser();
        var friend = newUser();
        setPhone(friend, "+40712345678");
        var created = as(owner, post("/groups").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Crew\"}"))
                .andExpect(status().isCreated());
        String groupId = read(created, "$.data.id");
        as(friend, post("/groups/join/" + read(created, "$.data.joinCode"))).andExpect(status().isOk());

        var friendInList = "$.data.members[?(@.userId == '" + friend.id() + "')].phone";
        var ownerInList = "$.data.members[?(@.userId == '" + owner.id() + "')].phone";
        as(owner, get("/groups/" + groupId)).andExpect(jsonPath(friendInList).value("+40712345678"))
                .andExpect(jsonPath(ownerInList).value((Object) null));

        as(friend, delete("/me/phone")).andExpect(status().isOk()).andExpect(jsonPath("$.data.phone").isEmpty());
        as(owner, get("/groups/" + groupId)).andExpect(jsonPath(friendInList).value((Object) null));
        assertThat(redis.opsForHash().hasKey("user:" + friend.id(), "phone")).isFalse();
    }

    private ResultActions setPhone(TestUser user, String phone) throws Exception {
        return as(user, put("/me/phone").contentType(MediaType.APPLICATION_JSON)
                .content("{\"phone\":\"%s\"}".formatted(phone)));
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

    private static String read(ResultActions result, String path) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), path);
    }
}
