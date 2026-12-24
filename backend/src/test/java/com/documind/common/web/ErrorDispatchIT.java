package com.documind.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.documind.common.exception.ErrorCode;
import com.documind.support.AbstractIntegrationTest;
import com.documind.support.TestData;
import com.documind.support.TestcontainersConfiguration;
import com.documind.user.UserRepository;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies a real servlet container {@code ERROR} dispatch when a database failure escapes
 * {@code JwtAuthenticationFilter}. MockMvc cannot exercise container ERROR dispatches, so this test starts
 * embedded Tomcat on a random port and sends real HTTP requests with JDK {@link HttpClient}.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.ai.model.chat=none",
                "spring.ai.model.embedding=none",
                "documind.ai.validation.enabled=false",
                "documind.security.jwt.secret=" + AbstractIntegrationTest.TEST_JWT_SECRET
        })
@Import(TestcontainersConfiguration.class)
class ErrorDispatchIT {

    private static final String PASSWORD = "Str0ngPass!";
    private static final String API_CSP = "default-src 'none'; frame-ancestors 'none'";
    private static final String PERMISSIONS_POLICY = "camera=(), microphone=(), geolocation=()";

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper jsonMapper;

    @MockitoSpyBean
    UserRepository users;

    @Test
    void aValidTokenReachesTheEndpointWhenTheDatabaseIsHealthy() throws Exception {
        RegisteredUser user = registerAndLogin();

        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(uri("/api/v1/users/me"))
                        .header("Authorization", "Bearer " + user.accessToken())
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = jsonMapper.readTree(response.body());
        assertThat(body.get("id").asString()).isEqualTo(user.userId().toString());
    }

    @Test
    void aDatabaseFailureInTheJwtFilterTriggersAnErrorDispatchReturning500Not401() throws Exception {
        RegisteredUser user = registerAndLogin();
        String sensitiveMessage = "Connection refused: jdbc:postgresql://db-internal:5432/documind; "
                + "SELECT id, email, role FROM users";
        doThrow(new DataAccessResourceFailureException(sensitiveMessage))
                .when(users).findAuthViewById(user.userId());

        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(uri("/api/v1/users/me"))
                        .header("Authorization", "Bearer " + user.accessToken())
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(500).isNotEqualTo(401);
        assertThat(response.headers().firstValue("Content-Type"))
                .hasValueSatisfying(value -> assertThat(value).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE));

        String traceHeader = response.headers().firstValue(TraceIdFilter.TRACE_ID_HEADER).orElse(null);
        assertThat(traceHeader).isNotNull().matches("[0-9a-f]{16}");

        String rawBody = response.body();
        JsonNode body = jsonMapper.readTree(rawBody);
        assertThat(body.get("type").asString()).isEqualTo("about:blank");
        assertThat(body.get("status").asInt()).isEqualTo(500);
        assertThat(body.get("title").asString()).isEqualTo("Internal Server Error");
        assertThat(body.get("errorCode").asString()).isEqualTo("INTERNAL_ERROR");
        assertThat(body.get("detail").asString()).isEqualTo(ErrorCode.INTERNAL_ERROR.defaultDetail());
        assertThat(body.get("instance").asString()).isEqualTo("/api/v1/users/me");
        assertThat(body.get("traceId").asString()).isEqualTo(traceHeader);
        assertThat(body.get("timestamp").asString()).isNotBlank();
        assertThat(body.has("properties")).isFalse();

        assertThat(rawBody).doesNotContain(
                "jdbc:",
                "SELECT",
                "db-internal",
                "DataAccessResourceFailureException",
                "org.springframework",
                "com.documind",
                "\tat ",
                "Exception");

        // Proves JWT decoding succeeded (extracted userId) and the filter did not run again during ERROR dispatch.
        verify(users, times(1)).findAuthViewById(user.userId());

        assertThat(response.headers().firstValue("Content-Security-Policy")).contains(API_CSP);
        assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        assertThat(response.headers().firstValue("X-Frame-Options")).contains("DENY");
        assertThat(response.headers().firstValue("Referrer-Policy")).contains("no-referrer");
        assertThat(response.headers().firstValue("Permissions-Policy")).contains(PERMISSIONS_POLICY);
    }

    private RegisteredUser registerAndLogin() throws Exception {
        String email = TestData.uniqueEmail();
        HttpResponse<String> registerResponse = postJson("/api/v1/auth/register", Map.of(
                "fullName", "Error Dispatch User",
                "email", email,
                "password", PASSWORD));
        assertThat(registerResponse.statusCode()).isEqualTo(201);
        UUID userId = UUID.fromString(jsonMapper.readTree(registerResponse.body()).get("id").asString());

        HttpResponse<String> loginResponse = postJson("/api/v1/auth/login", Map.of(
                "email", email,
                "password", PASSWORD));
        assertThat(loginResponse.statusCode()).isEqualTo(200);
        String accessToken = jsonMapper.readTree(loginResponse.body()).get("accessToken").asString();
        return new RegisteredUser(userId, accessToken);
    }

    private HttpResponse<String> postJson(String path, Map<String, String> payload) throws Exception {
        return http.send(
                HttpRequest.newBuilder(uri(path))
                        .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                        .POST(HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(payload)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private record RegisteredUser(UUID userId, String accessToken) {
    }
}
