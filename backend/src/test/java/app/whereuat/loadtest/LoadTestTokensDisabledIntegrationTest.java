package app.whereuat.loadtest;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Default configuration: the endpoint must not exist. */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "whereuat.auth.code-secret=test-secret",
        "whereuat.auth.jwt.allow-ephemeral-key=true",
        "whereuat.email.mode=log"
})
class LoadTestTokensDisabledIntegrationTest {

    @Container
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8").withExposedPorts(6379);

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Test
    void endpointIsNotExposedWhenTheFlagIsOff() throws Exception {
        assertThat(context.getBeansOfType(LoadTestTokenService.class)).isEmpty();

        mvc.perform(post("/internal/test/tokens")
                        .header("X-Loadtest-Secret", "anything")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userIds\":[\"synth-000001\"]}"))
                // Same as any unknown path without a token: the public chain isn't opened for it.
                .andExpect(status().isUnauthorized());
    }
}
