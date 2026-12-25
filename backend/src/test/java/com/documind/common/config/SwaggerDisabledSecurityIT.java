package com.documind.common.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.support.AbstractIntegrationTest;
import com.documind.support.TestUsers;
import com.documind.support.TestUsers.LoggedInUser;
import com.documind.support.TestcontainersConfiguration;
import com.documind.user.UserRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies that setting {@code SWAGGER_ENABLED=false} disables OpenAPI docs and Swagger UI, never serves
 * {@link SecurityConfig#SWAGGER_CSP} (including {@code 'unsafe-inline'}), returns consistent ProblemDetail
 * responses, and leaves existing API and Actuator security rules unchanged.
 */
@SpringBootTest(properties = {
        "SWAGGER_ENABLED=false",
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "documind.ai.validation.enabled=false",
        "documind.ai.health.ollama-probe-enabled=false",
        "documind.scheduling.enabled=false",
        "documind.security.jwt.secret=" + AbstractIntegrationTest.TEST_JWT_SECRET,
        "documind.storage.path=${java.io.tmpdir}/documind-test-storage"
})
@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
class SwaggerDisabledSecurityIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    Environment environment;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    UserRepository users;

    private TestUsers testUsers;
    private final List<UUID> createdUserIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        testUsers = new TestUsers(mvc, jsonMapper);
    }

    @AfterEach
    void tearDown() {
        for (UUID userId : createdUserIds) {
            users.deleteById(userId);
        }
        createdUserIds.clear();
    }

    @Test
    void swaggerPropertiesAreDisabledInEnvironment() {
        assertThat(environment.getProperty("springdoc.api-docs.enabled", Boolean.class)).isFalse();
        assertThat(environment.getProperty("springdoc.swagger-ui.enabled", Boolean.class)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/v3/api-docs", "/v3/api-docs/swagger-config", "/swagger-ui/index.html", "/swagger-ui.html"})
    void swaggerEndpointsAreDeniedAndNeverServeSwaggerCsp(String path) throws Exception {
        MvcResult anonymous = mvc.perform(get(path))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"))
                .andReturn();
        assertStrictApiHeadersAndTraceMatch(anonymous);
        assertNoSwaggerLeak(anonymous);

        MvcResult asUser = mvc.perform(get(path).with(user("user").roles("USER")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"))
                .andReturn();
        assertStrictApiHeadersAndTraceMatch(asUser);
        assertNoSwaggerLeak(asUser);

        MvcResult asAdmin = mvc.perform(get(path).with(user("admin").roles("ADMIN")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"))
                .andReturn();
        assertStrictApiHeadersAndTraceMatch(asAdmin);
        assertNoSwaggerLeak(asAdmin);
    }

    @Test
    void existingApiSecurityBehaviorIsUnaffectedWhenSwaggerIsDisabled() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(header().string("Content-Security-Policy", SecurityConfig.API_CSP));

        mvc.perform(get("/actuator/info")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/info").with(user("user").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(get("/actuator/info").with(user("admin").roles("ADMIN"))).andExpect(status().isOk());

        mvc.perform(get("/api/v1/documents"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"))
                .andExpect(header().string("Content-Security-Policy", SecurityConfig.API_CSP));

        LoggedInUser registered = testUsers.registerAndLogin();
        createdUserIds.add(UUID.fromString(registered.id()));

        mvc.perform(get("/api/v1/users/me").header("Authorization", registered.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(registered.id()))
                .andExpect(header().string("Content-Security-Policy", SecurityConfig.API_CSP));
    }

    private void assertStrictApiHeadersAndTraceMatch(MvcResult result) throws Exception {
        String csp = result.getResponse().getHeader("Content-Security-Policy");
        assertThat(csp).isEqualTo(SecurityConfig.API_CSP);
        assertThat(csp).isNotEqualTo(SecurityConfig.SWAGGER_CSP);
        assertThat(csp).doesNotContain("unsafe-inline");
        assertThat(result.getResponse().getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(result.getResponse().getHeader("X-Frame-Options")).isEqualTo("DENY");
        assertThat(result.getResponse().getHeader("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(result.getResponse().getHeader("Permissions-Policy"))
                .isEqualTo(SecurityConfig.PERMISSIONS_POLICY);

        String traceHeader = result.getResponse().getHeader("X-Trace-Id");
        assertThat(traceHeader).matches("^[0-9a-f]{16}$");
        JsonNode body = jsonMapper.readTree(result.getResponse().getContentAsString());
        assertThat(body.get("traceId").asString()).isEqualTo(traceHeader);
    }

    private static void assertNoSwaggerLeak(MvcResult result) throws Exception {
        String body = result.getResponse().getContentAsString();
        assertThat(body)
                .doesNotContain("DocuMind AI API")
                .doesNotContain("Swagger UI")
                .doesNotContain("swagger-ui-bundle");
    }
}
