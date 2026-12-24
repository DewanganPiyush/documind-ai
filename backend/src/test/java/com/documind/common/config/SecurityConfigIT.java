package com.documind.common.config;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/** Actuator allowlist, Swagger availability and security headers (docs/architecture.md §2.5.2, §2.5.3). */
@AutoConfigureMockMvc
class SecurityConfigIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness"})
    void healthEndpointsArePublic(String path) throws Exception {
        mvc.perform(get(path))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void healthDetailsAreHiddenFromAnonymousUsers() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components").doesNotExist());
    }

    @Test
    void adminCanViewAiHealthComponentDetails() throws Exception {
        mvc.perform(get("/actuator/health").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components.ai.status").value("UP"))
                .andExpect(jsonPath("$.components.ai.details.chatProvider").value("ollama"))
                .andExpect(jsonPath("$.components.ai.details.embeddingProvider").value("ollama"))
                .andExpect(jsonPath("$.components.ai.details.probe").value("disabled"))
                .andExpect(jsonPath("$.components.ai.details.embeddingProfile").isNotEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator", "/actuator/env", "/actuator/heapdump", "/actuator/beans",
            "/actuator/configprops", "/actuator/loggers", "/actuator/threaddump", "/actuator/mappings"})
    void nonAllowlistedActuatorEndpointsAreDeniedEvenForAdmins(String path) throws Exception {
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).with(user("admin").roles("ADMIN"))).andExpect(status().isForbidden());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/env", "/actuator/beans"})
    void nonAllowlistedActuatorEndpointsAreDeniedForRegularUsers(String path) throws Exception {
        mvc.perform(get(path).with(user("user").roles("USER"))).andExpect(status().isForbidden());
    }

    @Test
    void infoRequiresAdminRole() throws Exception {
        mvc.perform(get("/actuator/info")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/info").with(user("user").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(get("/actuator/info").with(user("admin").roles("ADMIN"))).andExpect(status().isOk());
    }

    @Test
    void metricsRequireAdminRole() throws Exception {
        mvc.perform(get("/actuator/metrics")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/metrics").with(user("user").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(get("/actuator/metrics").with(user("admin").roles("ADMIN"))).andExpect(status().isOk());
    }

    @Test
    void apiRequiresAuthentication() throws Exception {
        mvc.perform(get("/api/v1/documents")).andExpect(status().isUnauthorized());
    }

    @Test
    void errorPathIsNotPublicForNormalRequests() throws Exception {
        // Only the container's ERROR dispatch may reach /error anonymously; a normal request needs authentication.
        mvc.perform(get("/error"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"));
    }

    @Test
    void directRequestToErrorPathByAnAuthenticatedUserIsNotFound() throws Exception {
        mvc.perform(get("/error").with(user("user").roles("USER")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
    }

    @Test
    void apiResponsesCarryTheStrictCspAndSecurityHeaders() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(header().string("Content-Security-Policy", SecurityConfig.API_CSP))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string("Permissions-Policy", SecurityConfig.PERMISSIONS_POLICY));
    }

    @Test
    void openApiDocumentIsServedWithTheSwaggerCsp() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("DocuMind AI API"))
                .andExpect(header().string("Content-Security-Policy", SecurityConfig.SWAGGER_CSP));
    }

    @Test
    void swaggerUiIsReachable() throws Exception {
        mvc.perform(get("/swagger-ui/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("swagger-ui")));
    }
}
