package app.whereuat.common;

import app.whereuat.email.EmailSender;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.RedisClusterConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Azure Managed Redis runs the OSS cluster policy (design §3), so keys live on different slots and Redis rejects any
 * multi-key script, transaction or command that spans slots. This runs the main flows against Redis in cluster mode
 * (one node with all slots: it enforces the same CROSSSLOT rules) through the cluster-aware client.
 */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "whereuat.auth.code-secret=test-secret",
        "whereuat.auth.jwt.allow-ephemeral-key=true",
        "whereuat.email.mode=test",
        "whereuat.email.max-per-minute=60000",
        "whereuat.email.poll-interval=20ms"
})
class RedisClusterModeIntegrationTest {
    private static final String PASSWORD = "correct-horse-battery";
    private static final Pattern CODE = Pattern.compile("\\b(\\d{6})\\b");
    /** Cluster nodes announce their own address, so the host must reach them on the same port. */
    private static final int PORT = freePort();

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8")
            .withCommand("redis-server", "--port", Integer.toString(PORT), "--cluster-enabled", "yes",
                    "--cluster-announce-ip", "127.0.0.1", "--appendonly", "no",
                    // Single node, bus port not published: nothing else can join. The default bus port is
                    // port + 10000, which can exceed 65535 for a random port.
                    "--cluster-port", "16379", "--cluster-bus-port-protected-mode", "no")
            .withExposedPorts(PORT)
            .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
                    new PortBinding(Ports.Binding.bindPort(PORT), new ExposedPort(PORT))));

    @DynamicPropertySource
    static void clusterNodes(DynamicPropertyRegistry registry) throws Exception {
        var assigned = REDIS.execInContainer("redis-cli", "-p", Integer.toString(PORT),
                "CLUSTER", "ADDSLOTSRANGE", "0", "16383");
        assertThat(assigned.getStdout()).contains("OK");
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!REDIS.execInContainer("redis-cli", "-p", Integer.toString(PORT), "CLUSTER", "INFO")
                .getStdout().contains("cluster_state:ok")) {
            assertThat(System.nanoTime()).as("cluster ready").isLessThan(deadline);
            Thread.sleep(100);
        }
        registry.add("spring.data.redis.cluster.nodes", () -> "127.0.0.1:" + PORT);
        // As on Azure: every address the cluster advertises is mapped to the configured host name.
        registry.add("whereuat.redis.cluster-announced-host", () -> "localhost");
    }

    @TestConfiguration
    static class CapturingEmailConfig {
        @Bean
        CapturingEmailSender capturingEmailSender() {
            return new CapturingEmailSender();
        }
    }

    static class CapturingEmailSender implements EmailSender {
        private final ConcurrentHashMap<String, BlockingQueue<String>> codes = new ConcurrentHashMap<>();

        @Override
        public void send(app.whereuat.email.RenderedEmail email) {
            var matcher = CODE.matcher(email.text());
            assertThat(matcher.find()).isTrue();
            codes.computeIfAbsent(email.to(), to -> new LinkedBlockingQueue<>()).add(matcher.group(1));
        }

        String awaitCode(String to) throws InterruptedException {
            var code = codes.computeIfAbsent(to, ignored -> new LinkedBlockingQueue<>()).poll(10, TimeUnit.SECONDS);
            assertThat(code).as("code emailed to " + to).isNotNull();
            return code;
        }
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    CapturingEmailSender emails;

    @Autowired
    RedisConnectionFactory connectionFactory;

    private record Account(String id, String username, String accessToken) {
    }

    @Test
    void theClientRunsInClusterMode() {
        try (var connection = connectionFactory.getConnection()) {
            assertThat(connection).isInstanceOf(RedisClusterConnection.class);
        }
    }

    @Test
    void signUpVerifySessionsAndPasswordResetWorkAcrossSlots() throws Exception {
        var username = "u" + UUID.randomUUID().toString().substring(0, 8);
        var email = username + "@example.com";
        postJson("/auth/register", "{\"username\":\"%s\",\"email\":\"%s\",\"password\":\"%s\"}"
                .formatted(username, email, PASSWORD)).andExpect(status().isAccepted());
        var verified = postJson("/auth/verify-email", "{\"email\":\"%s\",\"code\":\"%s\"}"
                .formatted(email, emails.awaitCode(email))).andExpect(status().isOk());

        var rotated = postJson("/auth/refresh", "{\"refreshToken\":\"%s\"}"
                .formatted(read(verified, "$.data.refreshToken"))).andExpect(status().isOk());
        postJson("/auth/refresh", "{\"refreshToken\":\"%s\"}".formatted(read(verified, "$.data.refreshToken")))
                .andExpect(jsonPath("$.error").value("REFRESH_TOKEN_REUSED"));

        postJson("/auth/forgot-password", "{\"email\":\"%s\"}".formatted(email)).andExpect(status().isAccepted());
        postJson("/auth/reset-password", "{\"email\":\"%s\",\"code\":\"%s\",\"newPassword\":\"%s\"}"
                .formatted(email, emails.awaitCode(email), PASSWORD + "-2")).andExpect(status().isOk());
        postJson("/auth/refresh", "{\"refreshToken\":\"%s\"}".formatted(read(rotated, "$.data.refreshToken")))
                .andExpect(status().isUnauthorized());
        postJson("/auth/login", "{\"identifier\":\"%s\",\"password\":\"%s\"}".formatted(username, PASSWORD + "-2"))
                .andExpect(status().isOk());
    }

    @Test
    void groupLifecycleWorksAcrossSlots() throws Exception {
        var owner = account();
        var member = account();

        var created = as(owner, post("/groups").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Crew\"}"))
                .andExpect(status().isCreated());
        var groupId = read(created, "$.data.id");
        as(member, post("/groups/join/" + read(created, "$.data.joinCode"))).andExpect(status().isOk());

        as(member, get("/me/groups")).andExpect(jsonPath("$.data[0].memberCount").value(2));
        as(owner, get("/groups/" + groupId)).andExpect(jsonPath("$.data.members.length()").value(2));
        var newCode = read(as(owner, post("/groups/" + groupId + "/join-code")).andExpect(status().isOk()),
                "$.data.joinCode");
        assertThat(newCode).isNotEqualTo(read(created, "$.data.joinCode"));

        // The owner leaves: ownership passes on; then deleting the last member's account deletes the group.
        as(owner, delete("/groups/" + groupId + "/members/" + owner.id())).andExpect(status().isOk());
        as(member, get("/groups/" + groupId)).andExpect(jsonPath("$.data.ownerId").value(member.id()));
        as(member, delete("/me")).andExpect(status().isOk());
        as(owner, post("/groups/join/" + newCode)).andExpect(status().isNotFound());
    }

    private Account account() throws Exception {
        var username = "u" + UUID.randomUUID().toString().substring(0, 8);
        var email = username + "@example.com";
        postJson("/auth/register", "{\"username\":\"%s\",\"email\":\"%s\",\"password\":\"%s\"}"
                .formatted(username, email, PASSWORD)).andExpect(status().isAccepted());
        var verified = postJson("/auth/verify-email", "{\"email\":\"%s\",\"code\":\"%s\"}"
                .formatted(email, emails.awaitCode(email))).andExpect(status().isOk());
        var token = read(verified, "$.data.accessToken");
        var me = mvc.perform(get("/me").header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        return new Account(read(me, "$.data.id"), username, token);
    }

    private ResultActions as(Account account, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + account.accessToken()));
    }

    private ResultActions postJson(String path, String body) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String read(ResultActions result, String path) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), path);
    }

    private static int freePort() {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
