package com.documind.common.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.support.AbstractIntegrationTest;
import com.documind.support.TestUsers;
import com.documind.support.TestUsers.LoggedInUser;
import com.documind.user.UserRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Actuator allowlist, Swagger availability and security headers (docs/architecture.md §2.5.2, §2.5.3). */
@AutoConfigureMockMvc
class SecurityConfigIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    UserRepository users;

    private final List<UUID> createdUserIds = new ArrayList<>();

    @AfterEach
    void tearDown() {
        for (UUID userId : createdUserIds) {
            users.deleteById(userId);
        }
        createdUserIds.clear();
    }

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
    void openApiDocumentMarksProtectedEndpointsWithBearerAuthAndKeepsRegisterAndLoginPublic() throws Exception {
        String raw = mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode root = jsonMapper.readTree(raw);

        // No global security requirement that would mislabel public endpoints as authenticated.
        assertThat(root.has("security")).isFalse();

        JsonNode bearer = root.path("components").path("securitySchemes").path("bearerAuth");
        assertThat(bearer.path("type").asString()).isEqualTo("http");
        assertThat(bearer.path("scheme").asString()).isEqualTo("bearer");
        assertThat(bearer.path("bearerFormat").asString()).isEqualTo("JWT");

        JsonNode paths = root.path("paths");

        // Public endpoints remain unauthenticated.
        assertPublicOperation(paths, "/api/v1/auth/register", "post");
        assertPublicOperation(paths, "/api/v1/auth/login", "post");

        // Every protected API operation advertises bearerAuth.
        assertProtectedOperation(paths, "/api/v1/auth/logout", "post");
        assertProtectedOperation(paths, "/api/v1/users/me", "get");
        assertProtectedOperation(paths, "/api/v1/users/me/password", "put");
        assertProtectedOperation(paths, "/api/v1/documents/upload", "post");
        assertProtectedOperation(paths, "/api/v1/documents", "get");
        assertProtectedOperation(paths, "/api/v1/documents/{id}", "get");
        assertProtectedOperation(paths, "/api/v1/documents/{id}/status", "get");
        assertProtectedOperation(paths, "/api/v1/documents/{id}/reprocess", "post");
        assertProtectedOperation(paths, "/api/v1/documents/{id}", "delete");
        assertProtectedOperation(paths, "/api/v1/conversations", "post");
        assertProtectedOperation(paths, "/api/v1/conversations", "get");
        assertProtectedOperation(paths, "/api/v1/conversations/{id}", "get");
        assertProtectedOperation(paths, "/api/v1/conversations/{id}/messages", "get");
        assertProtectedOperation(paths, "/api/v1/conversations/{id}/messages", "post");
        assertProtectedOperation(paths, "/api/v1/conversations/{id}", "delete");
        assertProtectedOperation(paths, "/api/v1/dashboard/summary", "get");
    }

    private static void assertPublicOperation(JsonNode paths, String path, String method) {
        JsonNode operation = paths.path(path).path(method);
        assertThat(operation.isMissingNode()).as("%s %s should exist in OpenAPI spec", method, path).isFalse();
        assertThat(operation.has("security"))
                .as("%s %s must not declare a security requirement", method, path)
                .isFalse();
    }

    private static void assertProtectedOperation(JsonNode paths, String path, String method) {
        JsonNode operation = paths.path(path).path(method);
        assertThat(operation.isMissingNode()).as("%s %s should exist in OpenAPI spec", method, path).isFalse();
        JsonNode security = operation.path("security");
        assertThat(security.isArray() && !security.isEmpty())
                .as("%s %s must advertise bearerAuth", method, path)
                .isTrue();
        assertThat(security.get(0).path("bearerAuth").isArray())
                .as("%s %s security entry must reference bearerAuth", method, path)
                .isTrue();
    }

    @Test
    void swaggerUiIsReachable() throws Exception {
        mvc.perform(get("/swagger-ui/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("swagger-ui")));
    }

    @Test
    void apiEndpointsCarryStrictSecurityHeadersAndTraceIdOn200And400And401And404() throws Exception {
        LoggedInUser registered = registerTrackedUser();

        // 200 OK
        MvcResult ok = mvc.perform(get("/api/v1/users/me")
                        .header("Authorization", registered.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        assertApiSecurityHeaders(ok);

        // 400 Bad Request
        MvcResult badRequest = mvc.perform(get("/api/v1/documents")
                        .param("page", "-1")
                        .header("Authorization", registered.bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andReturn();
        assertApiSecurityHeadersAndMatchingErrorTraceId(badRequest);

        // 401 Unauthorized
        MvcResult unauthorized = mvc.perform(get("/api/v1/documents"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"))
                .andReturn();
        assertApiSecurityHeadersAndMatchingErrorTraceId(unauthorized);

        // 404 Not Found
        MvcResult notFound = mvc.perform(get("/api/v1/documents/" + UUID.randomUUID())
                        .header("Authorization", registered.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"))
                .andReturn();
        assertApiSecurityHeadersAndMatchingErrorTraceId(notFound);
    }

    private LoggedInUser registerTrackedUser() throws Exception {
        LoggedInUser user = new TestUsers(mvc, jsonMapper).registerAndLogin();
        createdUserIds.add(UUID.fromString(user.id()));
        return user;
    }

    private static String assertApiSecurityHeaders(MvcResult result) {
        assertThat(result.getResponse().getHeader("Content-Security-Policy")).isEqualTo(SecurityConfig.API_CSP);
        assertThat(result.getResponse().getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(result.getResponse().getHeader("X-Frame-Options")).isEqualTo("DENY");
        assertThat(result.getResponse().getHeader("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(result.getResponse().getHeader("Permissions-Policy"))
                .isEqualTo(SecurityConfig.PERMISSIONS_POLICY);
        String traceId = result.getResponse().getHeader("X-Trace-Id");
        assertThat(traceId).matches("^[0-9a-f]{16}$");
        return traceId;
    }

    private void assertApiSecurityHeadersAndMatchingErrorTraceId(MvcResult result) throws Exception {
        String traceHeader = assertApiSecurityHeaders(result);
        JsonNode body = jsonMapper.readTree(result.getResponse().getContentAsString());
        assertThat(body.get("traceId").asString()).isEqualTo(traceHeader);
    }
}
