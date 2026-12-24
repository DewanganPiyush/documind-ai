package com.documind.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.auth.password.BcryptSafePasswordValidator;
import com.documind.support.AbstractIntegrationTest;
import com.documind.support.TestData;
import com.documind.support.TestUsers;
import com.documind.support.TestUsers.LoggedInUser;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code GET /api/v1/users/me} and {@code PUT /api/v1/users/me/password} (docs/api-documentation.md §6.2, §6.3). */
@AutoConfigureMockMvc
class UserControllerIT extends AbstractIntegrationTest {

    private static final String ME = "/api/v1/users/me";
    private static final String PASSWORD_ENDPOINT = ME + "/password";
    private static final String REGISTER = "/api/v1/auth/register";
    private static final String LOGIN = "/api/v1/auth/login";
    private static final String NEW_PASSWORD = "NewStr0ngPass!";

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

    private TestUsers testUsers;

    @BeforeEach
    void setUp() {
        testUsers = new TestUsers(mvc, jsonMapper);
    }

    // --- GET /api/v1/users/me ---------------------------------------------------------------------------------

    @Test
    void returnsTheCallersProfileWithExactlyThePublicFields() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();

        String response = mvc.perform(get(ME).header("Authorization", user.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(user.id()))
                .andExpect(jsonPath("$.email").value(user.email()))
                .andExpect(jsonPath("$.fullName").value("Test User"))
                .andExpect(jsonPath("$.role").value("USER"))
                .andExpect(jsonPath("$.createdAt").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        JsonNode body = jsonMapper.readTree(response);
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("id", "fullName", "email", "role", "createdAt");
        assertThat(response).doesNotContain("passwordHash", "tokenVersion", "password", "$2a$");
    }

    @Test
    void withoutATokenItIsAuthenticationRequired() throws Exception {
        mvc.perform(get(ME))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"));
    }

    @Test
    void eachUserOnlyEverSeesTheirOwnProfile() throws Exception {
        LoggedInUser alice = testUsers.registerAndLogin();
        LoggedInUser bob = testUsers.registerAndLogin();

        mvc.perform(get(ME).header("Authorization", alice.bearer())).andExpect(jsonPath("$.id").value(alice.id()));
        mvc.perform(get(ME).header("Authorization", bob.bearer())).andExpect(jsonPath("$.id").value(bob.id()));
    }

    @Test
    void anotherUsersIdInTheRequestIsIgnoredOrNotRouted() throws Exception {
        LoggedInUser alice = testUsers.registerAndLogin();
        LoggedInUser bob = testUsers.registerAndLogin();

        // Query parameters can't change who "me" is
        mvc.perform(get(ME).param("id", bob.id()).param("userId", bob.id())
                        .header("Authorization", alice.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(alice.id()));
        // There is no endpoint that loads a user by ID
        mvc.perform(get("/api/v1/users/" + bob.id()).header("Authorization", alice.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
    }

    // --- PUT /api/v1/users/me/password ------------------------------------------------------------------------

    @Test
    void successfulPasswordChangeUpdatesHashIncrementsVersionOnceAndRevokesOldToken() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        Map<String, Object> before = userState(user.id());
        String oldHash = (String) before.get("password_hash");
        Instant updatedBefore = ((Timestamp) before.get("updated_at")).toInstant();
        assertThat(before.get("token_version")).isEqualTo(0);

        changePassword(user.bearer(), TestUsers.PASSWORD, NEW_PASSWORD)
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        Map<String, Object> after = userState(user.id());
        String newHash = (String) after.get("password_hash");
        assertThat(newHash).startsWith("$2a$10$").isNotEqualTo(oldHash);
        assertThat(passwordEncoder.matches(NEW_PASSWORD, newHash)).isTrue();
        assertThat(after.get("token_version")).isEqualTo(1);
        assertThat(((Timestamp) after.get("updated_at")).toInstant()).isAfterOrEqualTo(updatedBefore);

        mvc.perform(get(ME).header("Authorization", user.bearer()))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("TOKEN_REVOKED"));

        login(user.email(), TestUsers.PASSWORD)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("INVALID_CREDENTIALS"));

        String freshToken = accessToken(login(user.email(), NEW_PASSWORD).andExpect(status().isOk()).andReturn());
        Jwt jwt = jwtDecoder.decode(freshToken);
        assertThat(((Number) jwt.getClaim("ver")).intValue()).isEqualTo(1);
        mvc.perform(get(ME).header("Authorization", "Bearer " + freshToken)).andExpect(status().isOk());
    }

    @Test
    void incorrectCurrentPasswordReturns422AndKeepsCurrentTokenAndDatabaseUnchanged() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        String originalHash = (String) userState(user.id()).get("password_hash");

        changePassword(user.bearer(), "Wr0ngPass!", NEW_PASSWORD)
                .andExpect(status().isUnprocessableContent())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("CURRENT_PASSWORD_INCORRECT"));

        Map<String, Object> after = userState(user.id());
        assertThat(after.get("password_hash")).isEqualTo(originalHash);
        assertThat(after.get("token_version")).isEqualTo(0);
        mvc.perform(get(ME).header("Authorization", user.bearer())).andExpect(status().isOk());
    }

    @Test
    void identicalNewAndCurrentPasswordReturns400WithoutEchoingOrUpdating() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        String originalHash = (String) userState(user.id()).get("password_hash");

        MvcResult result = changePassword(user.bearer(), TestUsers.PASSWORD, TestUsers.PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("newPassword"))
                .andReturn();

        assertThat(result.getResponse().getContentAsString()).doesNotContain(TestUsers.PASSWORD);
        Map<String, Object> after = userState(user.id());
        assertThat(after.get("password_hash")).isEqualTo(originalHash);
        assertThat(after.get("token_version")).isEqualTo(0);
        mvc.perform(get(ME).header("Authorization", user.bearer())).andExpect(status().isOk());
    }

    @Test
    void nfcAndNfdEquivalentPasswordsAreRejectedAsIdentical() throws Exception {
        String nfc = "\u00E9bcdefg1";
        String nfd = "e\u0301bcdefg1";
        LoggedInUser user = registerAndLogin(nfc);
        String originalHash = (String) userState(user.id()).get("password_hash");

        changePassword(user.bearer(), nfc, nfd)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("newPassword"));
        changePassword(user.bearer(), nfd, nfc)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("newPassword"));

        Map<String, Object> after = userState(user.id());
        assertThat(after.get("password_hash")).isEqualTo(originalHash);
        assertThat(after.get("token_version")).isEqualTo(0);
        mvc.perform(get(ME).header("Authorization", user.bearer())).andExpect(status().isOk());
    }

    @Test
    void validCrossFormNfcAndNfdPasswordChangeWorks() throws Exception {
        LoggedInUser user = registerAndLogin("e\u0301bcdefg1");

        changePassword(user.bearer(), "\u00E9bcdefg1", "e\u0301bcdefg2")
                .andExpect(status().isNoContent());

        login(user.email(), "\u00E9bcdefg2").andExpect(status().isOk());
    }

    @Test
    void invalidNewPasswordAndBlankCurrentPasswordReturn400WithoutUpdatingDatabase() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        String originalHash = (String) userState(user.id()).get("password_hash");

        for (String invalid : new String[] {"abc1", "abcdefgh", "12345678"}) {
            MvcResult result = changePassword(user.bearer(), TestUsers.PASSWORD, invalid)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("newPassword"))
                    .andReturn();
            assertThat(result.getResponse().getContentAsString()).doesNotContain(invalid);
        }

        changePassword(user.bearer(), "   ", NEW_PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("currentPassword"));

        Map<String, Object> after = userState(user.id());
        assertThat(after.get("password_hash")).isEqualTo(originalHash);
        assertThat(after.get("token_version")).isEqualTo(0);
        mvc.perform(get(ME).header("Authorization", user.bearer())).andExpect(status().isOk());
    }

    @Test
    void newPasswordByteLimitIsEnforcedAt72Bytes() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        String tooLong = "a1b" + "\u20AC".repeat(23) + "x";              // 73 UTF-8 bytes
        String boundary = "a1b2" + "\uD83D\uDE00".repeat(17);             // 72 UTF-8 bytes
        String originalHash = (String) userState(user.id()).get("password_hash");

        changePassword(user.bearer(), TestUsers.PASSWORD, tooLong)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("newPassword"))
                .andExpect(jsonPath("$.fieldErrors[0].message").value(BcryptSafePasswordValidator.TOO_LONG));

        assertThat(userState(user.id()).get("password_hash")).isEqualTo(originalHash);
        assertThat(userState(user.id()).get("token_version")).isEqualTo(0);

        changePassword(user.bearer(), TestUsers.PASSWORD, boundary)
                .andExpect(status().isNoContent());
        login(user.email(), boundary).andExpect(status().isOk());
    }

    @Test
    void currentPasswordOver72BytesReturns422Not500AndKeepsTokenValid() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        String tooLong = "a1b" + "\u20AC".repeat(23) + "x";              // 73 UTF-8 bytes
        String originalHash = (String) userState(user.id()).get("password_hash");

        changePassword(user.bearer(), tooLong, NEW_PASSWORD)
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.errorCode").value("CURRENT_PASSWORD_INCORRECT"));

        Map<String, Object> after = userState(user.id());
        assertThat(after.get("password_hash")).isEqualTo(originalHash);
        assertThat(after.get("token_version")).isEqualTo(0);
        mvc.perform(get(ME).header("Authorization", user.bearer())).andExpect(status().isOk());
    }

    @Test
    void passwordChangeWithoutAuthenticationReturns401() throws Exception {
        mvc.perform(put(PASSWORD_ENDPOINT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                                "currentPassword", TestUsers.PASSWORD,
                                "newPassword", NEW_PASSWORD))))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"));
    }

    @Test
    void missingNewPasswordReturns400AndLeavesDatabaseAndTokenUnchanged() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        String originalHash = (String) userState(user.id()).get("password_hash");

        mvc.perform(put(PASSWORD_ENDPOINT)
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("currentPassword", TestUsers.PASSWORD))))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("newPassword"));

        Map<String, Object> after = userState(user.id());
        assertThat(after.get("password_hash")).isEqualTo(originalHash);
        assertThat(after.get("token_version")).isEqualTo(0);
        mvc.perform(get(ME).header("Authorization", user.bearer())).andExpect(status().isOk());
    }

    @Test
    void explicitNullNewPasswordReturns400AndLeavesDatabaseAndTokenUnchanged() throws Exception {
        LoggedInUser user = testUsers.registerAndLogin();
        String originalHash = (String) userState(user.id()).get("password_hash");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("currentPassword", TestUsers.PASSWORD);
        body.put("newPassword", null);

        mvc.perform(put(PASSWORD_ENDPOINT)
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("newPassword"));

        Map<String, Object> after = userState(user.id());
        assertThat(after.get("password_hash")).isEqualTo(originalHash);
        assertThat(after.get("token_version")).isEqualTo(0);
        mvc.perform(get(ME).header("Authorization", user.bearer())).andExpect(status().isOk());
    }

    // --- helpers ----------------------------------------------------------------------------------------------

    private LoggedInUser registerAndLogin(String password) throws Exception {
        String email = TestData.uniqueEmail();
        String id = jsonMapper.readTree(mvc.perform(post(REGISTER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                                "fullName", "Password User",
                                "email", email,
                                "password", password))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString()).get("id").asString();
        String token = accessToken(login(email, password).andExpect(status().isOk()).andReturn());
        return new LoggedInUser(id, email, token);
    }

    private ResultActions changePassword(String bearer, String currentPassword, String newPassword) throws Exception {
        return mvc.perform(put(PASSWORD_ENDPOINT)
                .header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of(
                        "currentPassword", currentPassword,
                        "newPassword", newPassword))));
    }

    private ResultActions login(String email, String password) throws Exception {
        return mvc.perform(post(LOGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of("email", email, "password", password))));
    }

    private String accessToken(MvcResult loginResult) throws Exception {
        return jsonMapper.readTree(loginResult.getResponse().getContentAsString()).get("accessToken").asString();
    }

    private Map<String, Object> userState(String userId) {
        return jdbc.queryForMap(
                "SELECT password_hash, token_version, updated_at FROM users WHERE id = ?::uuid", userId);
    }
}
