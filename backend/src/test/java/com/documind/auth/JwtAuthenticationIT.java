package com.documind.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.common.web.TraceIdFilter;
import com.documind.support.AbstractIntegrationTest;
import com.documind.support.TestUsers;
import com.documind.support.TestUsers.LoggedInUser;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import jakarta.servlet.Filter;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.ExceptionTranslationFilter;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The JWT filter inside the running application (docs/architecture.md §2.5.1 test list, testing-strategy #11/#16):
 * real tokens, real database, every response checked for the agreed {@code ProblemDetail}.
 */
@AutoConfigureMockMvc
class JwtAuthenticationIT extends AbstractIntegrationTest {

    private static final String ME = "/api/v1/users/me";

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    JwtEncoder jwtEncoder;

    @Autowired
    FilterChainProxy filterChainProxy;

    private TestUsers testUsers;

    @BeforeEach
    void setUp() {
        testUsers = new TestUsers(mvc, jsonMapper);
    }

    // --- valid and anonymous ----------------------------------------------------------------------------------

    @Test
    void aValidTokenAuthenticates() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();

        mvc.perform(get(ME).header("Authorization", user.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(user.id()));
    }

    @Test
    void theBearerSchemeIsCaseInsensitive() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();

        mvc.perform(get(ME).header("Authorization", "bearer " + user.accessToken())).andExpect(status().isOk());
    }

    @Test
    void withoutATokenAProtectedPathIsAuthenticationRequired() throws Exception {
        expectProblem(mvc.perform(get(ME)), 401, "AUTHENTICATION_REQUIRED");
    }

    @Test
    void aBasicHeaderIsTreatedAsUnauthenticated() throws Exception {
        expectProblem(mvc.perform(get(ME).header("Authorization", "Basic dXNlcjpwYXNz")),
                401, "AUTHENTICATION_REQUIRED");
    }

    // --- TOKEN_INVALID ----------------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"Bearer", "Bearer ", "Bearer a b", "Bearer not-a-jwt", "Bearer a.b.c"})
    void malformedOrGarbageTokensAreTokenInvalid(String header) throws Exception {
        expectProblem(mvc.perform(get(ME).header("Authorization", header)), 401, "TOKEN_INVALID");
    }

    @Test
    void twoAuthorizationHeadersAreTokenInvalid() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();

        expectProblem(mvc.perform(get(ME).header("Authorization", user.bearer(), "Basic dXNlcjpwYXNz")),
                401, "TOKEN_INVALID");
    }

    @Test
    void anExpiredTokenIsTokenInvalid() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        Instant past = Instant.now().minusSeconds(7200);
        String expired = encode(jwtEncoder, claims(user.id(), 0, "documind", past, past.plusSeconds(3600)));

        expectProblem(mvc.perform(get(ME).header("Authorization", "Bearer " + expired)), 401, "TOKEN_INVALID");
    }

    @Test
    void aTokenSignedWithAnotherKeyIsTokenInvalid() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        JwtEncoder otherKey = NimbusJwtEncoder.withSecretKey(new SecretKeySpec(
                        "another-key-that-is-at-least-32-bytes-long".getBytes(StandardCharsets.US_ASCII), "HmacSHA256"))
                .algorithm(MacAlgorithm.HS256).build();
        String forged = encode(otherKey, claims(user.id(), 0, "documind", Instant.now(), Instant.now().plusSeconds(600)));

        expectProblem(mvc.perform(get(ME).header("Authorization", "Bearer " + forged)), 401, "TOKEN_INVALID");
    }

    @Test
    void anUnsignedAlgNoneTokenIsTokenInvalid() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        String unsigned = new PlainJWT(new JWTClaimsSet.Builder()
                .subject(user.id()).claim("ver", 0).issuer("documind")
                .issueTime(new java.util.Date()).expirationTime(new java.util.Date(System.currentTimeMillis() + 600_000))
                .build()).serialize();

        expectProblem(mvc.perform(get(ME).header("Authorization", "Bearer " + unsigned)), 401, "TOKEN_INVALID");
    }

    @Test
    void aWrongIssuerIsTokenInvalid() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        String token = encode(jwtEncoder, claims(user.id(), 0, "someone-else", Instant.now(),
                Instant.now().plusSeconds(600)));

        expectProblem(mvc.perform(get(ME).header("Authorization", "Bearer " + token)), 401, "TOKEN_INVALID");
    }

    // --- TOKEN_REVOKED ----------------------------------------------------------------------------------------

    @Test
    void aDisabledUserIsRevokedImmediately() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        jdbc.update("UPDATE users SET enabled = FALSE WHERE id = ?::uuid", user.id());

        expectProblem(mvc.perform(get(ME).header("Authorization", user.bearer())), 401, "TOKEN_REVOKED");
    }

    @Test
    void aDeletedUserIsRevoked() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        jdbc.update("DELETE FROM users WHERE id = ?::uuid", user.id());

        expectProblem(mvc.perform(get(ME).header("Authorization", user.bearer())), 401, "TOKEN_REVOKED");
    }

    @Test
    void aTokenWithAnOutdatedVersionIsRevoked() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        jdbc.update("UPDATE users SET token_version = token_version + 1 WHERE id = ?::uuid", user.id());

        expectProblem(mvc.perform(get(ME).header("Authorization", user.bearer())), 401, "TOKEN_REVOKED");
        // A new login picks up the new version and works again
        mvc.perform(get(ME).header("Authorization", "Bearer " + testUsers.login(user.email())))
                .andExpect(status().isOk());
    }

    @Test
    void aTokenForAUserThatNeverExistedIsRevoked() throws Exception {
        String token = encode(jwtEncoder, claims(UUID.randomUUID().toString(), 0, "documind", Instant.now(),
                Instant.now().plusSeconds(600)));

        expectProblem(mvc.perform(get(ME).header("Authorization", "Bearer " + token)), 401, "TOKEN_REVOKED");
    }

    // --- roles come from the database -------------------------------------------------------------------------

    @Test
    void promotionAndDemotionTakeEffectOnTheSameToken() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();

        expectProblem(mvc.perform(get("/actuator/metrics").header("Authorization", user.bearer())),
                403, "ACCESS_DENIED");

        jdbc.update("UPDATE users SET role = 'ADMIN' WHERE id = ?::uuid", user.id());
        mvc.perform(get("/actuator/metrics").header("Authorization", user.bearer())).andExpect(status().isOk());

        jdbc.update("UPDATE users SET role = 'USER' WHERE id = ?::uuid", user.id());
        expectProblem(mvc.perform(get("/actuator/metrics").header("Authorization", user.bearer())),
                403, "ACCESS_DENIED");
    }

    @Test
    void anAdminTokenStillCannotReachNonAllowlistedActuatorEndpoints() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        jdbc.update("UPDATE users SET role = 'ADMIN' WHERE id = ?::uuid", user.id());

        expectProblem(mvc.perform(get("/actuator/env").header("Authorization", user.bearer())), 403, "ACCESS_DENIED");
    }

    // --- public paths -----------------------------------------------------------------------------------------

    @Test
    void onAPublicPathABrokenBearerTokenIsStillRejectedButBasicIsIgnored() throws Exception {
        expectProblem(mvc.perform(get("/actuator/health").header("Authorization", "Bearer a b")),
                401, "TOKEN_INVALID");
        mvc.perform(get("/actuator/health").header("Authorization", "Basic dXNlcjpwYXNz"))
                .andExpect(status().isOk());
    }

    @Test
    void loginStillWorksWithAStaleOrBrokenTokenInTheRequest() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        String body = jsonMapper.writeValueAsString(Map.of("email", user.email(), "password", TestUsers.PASSWORD));

        for (String header : List.of("Bearer garbage", "Bearer a b", user.bearer())) {
            mvc.perform(post("/api/v1/auth/login").header("Authorization", header)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk());
        }
    }

    // --- wiring -----------------------------------------------------------------------------------------------

    @Test
    void theFilterRunsBeforeAnonymousAuthenticationAndExceptionTranslation() {
        SecurityFilterChain apiChain = filterChainProxy.getFilterChains().stream()
                .filter(chain -> chain.getFilters().stream().anyMatch(JwtAuthenticationFilter.class::isInstance))
                .findFirst().orElseThrow();
        List<Class<?>> order = apiChain.getFilters().stream().<Class<?>>map(Filter::getClass).toList();

        int jwt = order.indexOf(JwtAuthenticationFilter.class);
        assertThat(jwt).isLessThan(order.indexOf(AnonymousAuthenticationFilter.class));
        assertThat(jwt).isLessThan(order.indexOf(ExceptionTranslationFilter.class));
        assertThat(order.stream().filter(JwtAuthenticationFilter.class::equals)).hasSize(1);
    }

    // --- helpers ----------------------------------------------------------------------------------------------

    private void expectProblem(ResultActions actions, int status, String errorCode) throws Exception {
        MvcResult result = actions
                .andExpect(status().is(status))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(status))
                .andExpect(jsonPath("$.errorCode").value(errorCode))
                .andReturn();
        JsonNode body = jsonMapper.readTree(result.getResponse().getContentAsString());
        assertThat(body.get("traceId").asString())
                .isEqualTo(result.getResponse().getHeader(TraceIdFilter.TRACE_ID_HEADER));
    }

    private static JwtClaimsSet claims(String subject, int version, String issuer, Instant issuedAt,
            Instant expiresAt) {
        return JwtClaimsSet.builder().subject(subject).claim("ver", version).issuer(issuer)
                .issuedAt(issuedAt).expiresAt(expiresAt).id(UUID.randomUUID().toString()).build();
    }

    private static String encode(JwtEncoder encoder, JwtClaimsSet claims) {
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}
