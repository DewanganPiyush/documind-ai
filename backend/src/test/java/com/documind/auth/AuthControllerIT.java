package com.documind.auth;

import static com.documind.support.TestData.uniqueEmail;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.auth.password.BcryptSafePasswordValidator;
import com.documind.support.AbstractIntegrationTest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /api/v1/auth/register}, {@code POST /api/v1/auth/login} and {@code POST /api/v1/auth/logout} end
 * to end: HTTP, validation, security rules, JWT and the real database.
 */
@AutoConfigureMockMvc
class AuthControllerIT extends AbstractIntegrationTest {

    private static final String REGISTER = "/api/v1/auth/register";
    private static final String LOGIN = "/api/v1/auth/login";
    private static final String LOGOUT = "/api/v1/auth/logout";
    private static final String ME = "/api/v1/users/me";
    private static final String PASSWORD = "Str0ngPass!";

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    JwtDecoder jwtDecoder;

    @Test
    void registrationCreatesAUserAndReturnsTheDocumentedFields() throws Exception {
        String email = uniqueEmail();

        MvcResult result = register(Map.of("fullName", "  Piyush Dewangan ", "email", email.toUpperCase(),
                "password", PASSWORD))
                .andExpect(status().isCreated())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.fullName").value("Piyush Dewangan"))
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.role").value("USER"))
                .andExpect(jsonPath("$.createdAt").isNotEmpty())
                .andReturn();

        JsonNode body = jsonMapper.readTree(result.getResponse().getContentAsString());
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("id", "fullName", "email", "role", "createdAt");
        assertThat(result.getResponse().getContentAsString()).doesNotContain(PASSWORD, "$2a$");

        String hash = jdbc.queryForObject("SELECT password_hash FROM users WHERE email = ?", String.class, email);
        assertThat(hash).startsWith("$2a$10$").isNotEqualTo(PASSWORD);
        assertThat(passwordEncoder.matches(PASSWORD, hash)).isTrue();
    }

    @Test
    void theSameEmailInADifferentCaseIsAConflict() throws Exception {
        String email = uniqueEmail();
        register(Map.of("fullName", "First", "email", email, "password", PASSWORD))
                .andExpect(status().isCreated());

        register(Map.of("fullName", "Second", "email", "  " + email.toUpperCase() + " ", "password", PASSWORD))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("EMAIL_ALREADY_EXISTS"))
                .andExpect(jsonPath("$.status").value(409));

        Integer count = jdbc.queryForObject("SELECT count(*) FROM users WHERE email = ?", Integer.class, email);
        assertThat(count).isEqualTo(1);
    }

    @Test
    void invalidFieldsAreReportedPerFieldWithoutEchoingThePassword() throws Exception {
        String weakPassword = "weakpass";             // no digit

        MvcResult result = register(Map.of("fullName", " A ", "email", "not-an-email", "password", weakPassword))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andReturn();

        JsonNode fieldErrors = jsonMapper.readTree(result.getResponse().getContentAsString()).get("fieldErrors");
        assertThat(fieldErrors.valueStream().map(e -> e.get("field").asString()))
                .containsExactlyInAnyOrder("fullName", "email", "password");
        assertThat(fieldErrors.valueStream().filter(e -> e.get("field").asString().equals("password"))
                .map(e -> e.get("message").asString())).containsExactly(BcryptSafePasswordValidator.NO_DIGIT);
        assertThat(result.getResponse().getContentAsString()).doesNotContain(weakPassword);
    }

    @Test
    void aPasswordOver72BytesIsAValidationErrorNotAServerError() throws Exception {
        String tooLong = "a1b" + "\u20AC".repeat(23) + "x";          // 73 bytes

        register(Map.of("fullName", "Long Password", "email", uniqueEmail(), "password", tooLong))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("password"))
                .andExpect(jsonPath("$.fieldErrors[0].message").value(BcryptSafePasswordValidator.TOO_LONG));
    }

    @Test
    void aPasswordOfExactly72BytesIsAccepted() throws Exception {
        register(Map.of("fullName", "Boundary", "email", uniqueEmail(), "password", "a1b2" + "\uD83D\uDE00".repeat(17)))
                .andExpect(status().isCreated());
    }

    @Test
    void theNfcFormOfThePasswordIsHashed() throws Exception {
        String email = uniqueEmail();

        register(Map.of("fullName", "Unicode", "email", email, "password", "e\u0301bcdefg1"))     // NFD input
                .andExpect(status().isCreated());

        String hash = jdbc.queryForObject("SELECT password_hash FROM users WHERE email = ?", String.class, email);
        assertThat(passwordEncoder.matches("\u00E9bcdefg1", hash)).isTrue();                     // NFC form
    }

    @Test
    void aRoleInTheRequestIsIgnored() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("fullName", "Mallory");
        body.put("email", uniqueEmail());
        body.put("password", PASSWORD);
        body.put("role", "ADMIN");

        register(body)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("USER"));
    }

    @Test
    void malformedJsonIsAProblemDetail400() throws Exception {
        mvc.perform(post(REGISTER).contentType(MediaType.APPLICATION_JSON).content("{\"email\":"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("MALFORMED_REQUEST"));
    }

    @Test
    void missingPasswordDuringRegistrationReturns400AndCreatesNoUser() throws Exception {
        String email = uniqueEmail();

        mvc.perform(post(REGISTER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("fullName", "Missing Pass", "email", email))))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("password"));

        Integer count = jdbc.queryForObject("SELECT count(*) FROM users WHERE email = ?", Integer.class, email);
        assertThat(count).isZero();
    }

    @Test
    void explicitNullPasswordDuringRegistrationReturns400AndCreatesNoUser() throws Exception {
        String email = uniqueEmail();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("fullName", "Null Pass");
        body.put("email", email);
        body.put("password", null);

        register(body)
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("password"));

        Integer count = jdbc.queryForObject("SELECT count(*) FROM users WHERE email = ?", Integer.class, email);
        assertThat(count).isZero();
    }

    @Test
    void onlyTheExactPostEndpointIsPublic() throws Exception {
        mvc.perform(get(REGISTER))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"));
        mvc.perform(post(REGISTER + "/").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(REGISTER + "/extra").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    // --- login ------------------------------------------------------------------------------------------------

    @Test
    void loginReturnsAnHs256TokenWithExactlyTheDocumentedClaims() throws Exception {
        String email = uniqueEmail();
        String userId = registerUser("Token Owner", email, PASSWORD);

        MvcResult result = login(email, PASSWORD)
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(3600))
                .andExpect(jsonPath("$.user.id").value(userId))
                .andExpect(jsonPath("$.user.fullName").value("Token Owner"))
                .andExpect(jsonPath("$.user.email").value(email))
                .andExpect(jsonPath("$.user.role").value("USER"))
                .andReturn();

        JsonNode body = jsonMapper.readTree(result.getResponse().getContentAsString());
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("accessToken", "tokenType", "expiresIn", "user");
        assertThat(body.get("user").propertyNames()).containsExactlyInAnyOrder("id", "fullName", "email", "role");
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");

        Jwt jwt = jwtDecoder.decode(body.get("accessToken").asString());
        assertThat(jwt.getHeaders()).containsEntry("alg", "HS256");
        assertThat(jwt.getClaims().keySet()).containsExactlyInAnyOrder("sub", "ver", "iat", "exp", "iss", "jti");
        assertThat(jwt.getSubject()).isEqualTo(userId);
        assertThat(jwt.getClaimAsString("iss")).isEqualTo("documind");
        assertThat(((Number) jwt.getClaim("ver")).intValue()).isZero();
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofMinutes(60));
        assertThat(body.get("accessToken").asString()).doesNotContain(email);
    }

    @Test
    void theTokenCarriesTheCurrentTokenVersionFromTheDatabase() throws Exception {
        String email = uniqueEmail();
        registerUser("Versioned", email, PASSWORD);
        jdbc.update("UPDATE users SET token_version = 5 WHERE email = ?", email);

        Jwt jwt = jwtDecoder.decode(accessToken(login(email, PASSWORD).andExpect(status().isOk()).andReturn()));

        assertThat(((Number) jwt.getClaim("ver")).intValue()).isEqualTo(5);
    }

    @Test
    void unknownEmailWrongPasswordAndDisabledAccountGetIdenticalResponses() throws Exception {
        String existing = uniqueEmail();
        registerUser("Existing", existing, PASSWORD);
        String disabled = uniqueEmail();
        registerUser("Disabled", disabled, PASSWORD);
        jdbc.update("UPDATE users SET enabled = FALSE WHERE email = ?", disabled);

        List<MvcResult> failures = List.of(
                login(uniqueEmail(), PASSWORD).andReturn(),           // unknown email
                login(existing, "Wr0ngPass!").andReturn(),            // wrong password
                login(disabled, PASSWORD).andReturn());               // correct password, disabled account

        List<Map<String, Object>> comparable = new java.util.ArrayList<>();
        for (MvcResult failure : failures) {
            assertThat(failure.getResponse().getStatus()).isEqualTo(401);
            assertThat(failure.getResponse().getContentType()).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            Map<String, Object> body = new HashMap<>(jsonMapper.readValue(
                    failure.getResponse().getContentAsString(), new TypeReference<Map<String, Object>>() {}));
            assertThat(body).containsEntry("errorCode", "INVALID_CREDENTIALS");
            body.remove("traceId");
            body.remove("timestamp");
            comparable.add(body);
        }
        assertThat(comparable.get(1)).isEqualTo(comparable.get(0));
        assertThat(comparable.get(2)).isEqualTo(comparable.get(0));
    }

    @Test
    void theEmailIsCaseInsensitiveForLogin() throws Exception {
        String email = uniqueEmail();
        registerUser("Case", email, PASSWORD);

        login("  " + email.toUpperCase() + " ", PASSWORD).andExpect(status().isOk());
    }

    @Test
    void nfcAndNfdFormsOfThePasswordAreInterchangeable() throws Exception {
        String nfc = "\u00E9bcdefg1";
        String nfd = "e\u0301bcdefg1";
        String registeredWithNfc = uniqueEmail();
        String registeredWithNfd = uniqueEmail();
        registerUser("NFC", registeredWithNfc, nfc);
        registerUser("NFD", registeredWithNfd, nfd);

        login(registeredWithNfc, nfd).andExpect(status().isOk());
        login(registeredWithNfc, nfc).andExpect(status().isOk());
        login(registeredWithNfd, nfc).andExpect(status().isOk());
    }

    @Test
    void aLoginPasswordOver72BytesIsAGeneric401NotA500() throws Exception {
        String email = uniqueEmail();
        String boundary = "a1b2" + "\uD83D\uDE00".repeat(17);              // exactly 72 bytes
        registerUser("Boundary", email, boundary);

        login(email, boundary).andExpect(status().isOk());
        login(email, boundary + "x")                                        // 73 bytes
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("INVALID_CREDENTIALS"));
    }

    @Test
    void missingLoginFieldsAreAValidationError() throws Exception {
        mvc.perform(post(LOGIN).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors.length()").value(2));
    }

    @Test
    void onlyTheExactPostLoginEndpointIsPublic() throws Exception {
        mvc.perform(get(LOGIN))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"));
    }

    // --- logout -----------------------------------------------------------------------------------------------

    @Test
    void logoutReturns204IncrementsTokenVersionOnceAndRevokesCurrentToken() throws Exception {
        String email = uniqueEmail();
        String userId = registerUser("Logout User", email, PASSWORD);
        String token = accessToken(login(email, PASSWORD).andExpect(status().isOk()).andReturn());

        Map<String, Object> before = jdbc.queryForMap(
                "SELECT token_version, updated_at FROM users WHERE id = ?::uuid", userId);
        assertThat(before.get("token_version")).isEqualTo(0);
        Instant updatedAtBefore = ((Timestamp) before.get("updated_at")).toInstant();

        mvc.perform(post(LOGOUT).header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        Map<String, Object> after = jdbc.queryForMap(
                "SELECT token_version, updated_at FROM users WHERE id = ?::uuid", userId);
        assertThat(after.get("token_version")).isEqualTo(1);
        assertThat(((Timestamp) after.get("updated_at")).toInstant()).isAfterOrEqualTo(updatedAtBefore);

        mvc.perform(get(ME).header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("TOKEN_REVOKED"));

        mvc.perform(post(LOGOUT).header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("TOKEN_REVOKED"));

        Integer version = jdbc.queryForObject(
                "SELECT token_version FROM users WHERE id = ?::uuid", Integer.class, userId);
        assertThat(version).isEqualTo(1);
    }

    @Test
    void logoutInvalidatesAllPreviouslyIssuedTokensForTheUser() throws Exception {
        String email = uniqueEmail();
        registerUser("Multi Session", email, PASSWORD);
        String token1 = accessToken(login(email, PASSWORD).andExpect(status().isOk()).andReturn());
        String token2 = accessToken(login(email, PASSWORD).andExpect(status().isOk()).andReturn());

        mvc.perform(get(ME).header("Authorization", "Bearer " + token1)).andExpect(status().isOk());
        mvc.perform(get(ME).header("Authorization", "Bearer " + token2)).andExpect(status().isOk());

        mvc.perform(post(LOGOUT).header("Authorization", "Bearer " + token1)).andExpect(status().isNoContent());

        mvc.perform(get(ME).header("Authorization", "Bearer " + token1))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("TOKEN_REVOKED"));
        mvc.perform(get(ME).header("Authorization", "Bearer " + token2))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("TOKEN_REVOKED"));
    }

    @Test
    void aNewLoginAfterLogoutIssuesAWorkingTokenWithTheNewVersion() throws Exception {
        String email = uniqueEmail();
        registerUser("Re Login", email, PASSWORD);
        String firstToken = accessToken(login(email, PASSWORD).andExpect(status().isOk()).andReturn());

        mvc.perform(post(LOGOUT).header("Authorization", "Bearer " + firstToken)).andExpect(status().isNoContent());

        String secondToken = accessToken(login(email, PASSWORD).andExpect(status().isOk()).andReturn());
        Jwt jwt = jwtDecoder.decode(secondToken);
        assertThat(((Number) jwt.getClaim("ver")).intValue()).isEqualTo(1);
        mvc.perform(get(ME).header("Authorization", "Bearer " + secondToken)).andExpect(status().isOk());
    }

    @Test
    void logoutWithoutAuthenticationReturns401() throws Exception {
        mvc.perform(post(LOGOUT))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"));
    }

    @Test
    void logoutOnlyRevokesTheAuthenticatedCallerEvenIfAnotherIdIsSupplied() throws Exception {
        String aliceEmail = uniqueEmail();
        String bobEmail = uniqueEmail();
        registerUser("Alice", aliceEmail, PASSWORD);
        String bobId = registerUser("Bob", bobEmail, PASSWORD);
        String aliceToken = accessToken(login(aliceEmail, PASSWORD).andExpect(status().isOk()).andReturn());
        String bobToken = accessToken(login(bobEmail, PASSWORD).andExpect(status().isOk()).andReturn());

        mvc.perform(post(LOGOUT)
                        .param("userId", bobId)
                        .param("id", bobId)
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isNoContent());

        mvc.perform(get(ME).header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("TOKEN_REVOKED"));
        mvc.perform(get(ME).header("Authorization", "Bearer " + bobToken)).andExpect(status().isOk());
        Integer bobVersion = jdbc.queryForObject(
                "SELECT token_version FROM users WHERE id = ?::uuid", Integer.class, bobId);
        assertThat(bobVersion).isZero();
    }

    // --- helpers ----------------------------------------------------------------------------------------------

    /** Registers a user and returns its ID. */
    private String registerUser(String fullName, String email, String password) throws Exception {
        MvcResult result = register(Map.of("fullName", fullName, "email", email, "password", password))
                .andExpect(status().isCreated())
                .andReturn();
        return jsonMapper.readTree(result.getResponse().getContentAsString()).get("id").asString();
    }

    private ResultActions login(String email, String password) throws Exception {
        return mvc.perform(post(LOGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of("email", email, "password", password))));
    }

    private String accessToken(MvcResult loginResult) throws Exception {
        return jsonMapper.readTree(loginResult.getResponse().getContentAsString()).get("accessToken").asString();
    }

    private ResultActions register(Map<String, ?> body) throws Exception {
        return mvc.perform(post(REGISTER)
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(body)));
    }
}
