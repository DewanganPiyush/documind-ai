package com.documind.user;

import static com.documind.support.TestData.uniqueEmail;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.support.AbstractIntegrationTest;
import jakarta.validation.Validator;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@link AdminSeeder} and {@link AdminAccountCreator} against real PostgreSQL and security filters. */
@AutoConfigureMockMvc
class AdminSeederIT extends AbstractIntegrationTest {

    private static final String ADMIN_PASSWORD = "AdminStr0ngPass!";
    private static final String OTHER_PASSWORD = "OtherStr0ngPass!";

    @Autowired
    UserRepository users;

    @Autowired
    AdminAccountCreator creator;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    Validator validator;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    @Test
    void seededAdminCanLogInAndAccessPermittedAdminActuatorEndpointsOnly() throws Exception {
        String email = uniqueEmail();

        seeder("  " + email.toUpperCase() + " ", ADMIN_PASSWORD, users).run(args());

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT full_name, role, enabled, password_hash, token_version FROM users WHERE email = ?", email);
        assertThat(row.get("full_name")).isEqualTo(AdminAccountCreator.DEFAULT_FULL_NAME);
        assertThat(row.get("role")).isEqualTo("ADMIN");
        assertThat(row.get("enabled")).isEqualTo(true);
        assertThat(row.get("token_version")).isEqualTo(0);
        String hash = (String) row.get("password_hash");
        assertThat(hash).startsWith("$2a$10$");
        assertThat(passwordEncoder.matches(ADMIN_PASSWORD, hash)).isTrue();

        JsonNode loginBody = jsonMapper.readTree(login(email, ADMIN_PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("ADMIN"))
                .andReturn().getResponse().getContentAsString());
        String bearer = "Bearer " + loginBody.get("accessToken").asString();

        mvc.perform(get("/api/v1/users/me").header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.role").value("ADMIN"));
        mvc.perform(get("/actuator/info").header("Authorization", bearer)).andExpect(status().isOk());
        mvc.perform(get("/actuator/metrics").header("Authorization", bearer)).andExpect(status().isOk());
        mvc.perform(get("/actuator/env").header("Authorization", bearer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
    }

    @Test
    void rerunningSeederWithDifferentPasswordDoesNotChangeStoredHashOrAccount() throws Exception {
        String email = uniqueEmail();
        seeder(email, ADMIN_PASSWORD, users).run(args());

        Map<String, Object> before = jdbc.queryForMap(
                "SELECT password_hash, token_version, updated_at FROM users WHERE email = ?", email);

        seeder(email, OTHER_PASSWORD, users).run(args());

        Map<String, Object> after = jdbc.queryForMap(
                "SELECT password_hash, token_version, updated_at FROM users WHERE email = ?", email);
        assertThat(after.get("password_hash")).isEqualTo(before.get("password_hash"));
        assertThat(after.get("token_version")).isEqualTo(before.get("token_version"));
        assertThat(((Timestamp) after.get("updated_at")).toInstant())
                .isEqualTo(((Timestamp) before.get("updated_at")).toInstant());

        login(email, ADMIN_PASSWORD).andExpect(status().isOk());
        login(email, OTHER_PASSWORD)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("INVALID_CREDENTIALS"));
    }

    @Test
    void existingUserAndDisabledAccountsAreNeverModified() {
        String userEmail = uniqueEmail();
        String originalUserHash = passwordEncoder.encode("UserStr0ngPass!");
        users.saveAndFlush(User.newUser(userEmail, originalUserHash, "Existing User", Role.USER));

        String disabledEmail = uniqueEmail();
        String originalDisabledHash = passwordEncoder.encode("DisabledPass1!");
        users.saveAndFlush(User.newUser(disabledEmail, originalDisabledHash, "Disabled User", Role.USER));
        jdbc.update("UPDATE users SET enabled = FALSE WHERE email = ?", disabledEmail);

        seeder(userEmail, ADMIN_PASSWORD, users).run(args());
        seeder(disabledEmail, ADMIN_PASSWORD, users).run(args());

        Map<String, Object> userRow = jdbc.queryForMap(
                "SELECT role, enabled, password_hash FROM users WHERE email = ?", userEmail);
        assertThat(userRow).containsEntry("role", "USER")
                .containsEntry("enabled", true)
                .containsEntry("password_hash", originalUserHash);

        Map<String, Object> disabledRow = jdbc.queryForMap(
                "SELECT role, enabled, password_hash FROM users WHERE email = ?", disabledEmail);
        assertThat(disabledRow).containsEntry("role", "USER")
                .containsEntry("enabled", false)
                .containsEntry("password_hash", originalDisabledHash);
    }

    @Test
    void duplicateEmailRaceRollsBackCleanlyAndLeavesDatabaseUsable() {
        String email = uniqueEmail();
        String existingHash = passwordEncoder.encode("ExistingPass1!");
        users.saveAndFlush(User.newUser(email, existingHash, "First Winner", Role.USER));

        // Simulate a concurrent instance passing existsByEmail before the first insert committed.
        UserRepository racingRepo = mock(UserRepository.class);
        when(racingRepo.existsByEmail(email)).thenReturn(false);

        // Uses the real Spring-proxied @Transactional AdminAccountCreator so PostgreSQL throws uk_users_email.
        seeder(email, ADMIN_PASSWORD, racingRepo).run(args());

        User reloaded = users.findByEmail(email).orElseThrow();
        assertThat(reloaded.getRole()).isEqualTo(Role.USER);
        assertThat(reloaded.getPasswordHash()).isEqualTo(existingHash);
        assertThat(reloaded.getFullName()).isEqualTo("First Winner");

        // Database and repository remain usable for subsequent reads and writes.
        String anotherEmail = uniqueEmail();
        User another = users.saveAndFlush(User.newUser(anotherEmail, existingHash, "After Race", Role.USER));
        assertThat(users.findById(another.getId())).isPresent();
        assertThat(reloaded.getUpdatedAt()).isBeforeOrEqualTo(Instant.now());
    }

    @Test
    void unrelatedDatabaseIntegrityViolationPropagatesAndCreatesNoAccount() {
        String email = uniqueEmail();
        jdbc.execute("ALTER TABLE users ADD CONSTRAINT ck_test_reject_seed_admin "
                + "CHECK (full_name <> 'Administrator') NOT VALID");
        try {
            assertThatThrownBy(() -> seeder(email, ADMIN_PASSWORD, users).run(args()))
                    .isInstanceOf(DataIntegrityViolationException.class);
        } finally {
            jdbc.execute("ALTER TABLE users DROP CONSTRAINT IF EXISTS ck_test_reject_seed_admin");
        }

        assertThat(users.existsByEmail(email)).isFalse();
    }

    private AdminSeeder seeder(String email, String password, UserRepository repository) {
        return new AdminSeeder(new AdminSeedProperties(email, password), repository, creator, passwordEncoder,
                validator);
    }

    private org.springframework.test.web.servlet.ResultActions login(String email, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of("email", email, "password", password))));
    }

    private static DefaultApplicationArguments args() {
        return new DefaultApplicationArguments();
    }
}
