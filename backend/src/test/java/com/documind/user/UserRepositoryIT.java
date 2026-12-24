package com.documind.user;

import static com.documind.support.TestData.uniqueEmail;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.documind.support.AbstractIntegrationTest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/** {@link User} mapping and {@link UserRepository} queries against the real V1 schema (Testcontainers). */
class UserRepositoryIT extends AbstractIntegrationTest {

    private static final String HASH = "$2a$10$abcdefghijklmnopqrstuuJ8tSxk0X1P0.mm4M8m2Wn8Vd3w2bF1e";

    @Autowired
    UserRepository users;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void aNewUserGetsAnIdTimestampsAndTheSchemaDefaults() {
        User saved = users.saveAndFlush(User.newUser(uniqueEmail(), HASH, "Test User", Role.USER));

        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getCreatedAt()).isNotNull();
        assertThat(saved.getUpdatedAt()).isNotNull();
        assertThat(saved.isEnabled()).isTrue();
        assertThat(saved.getTokenVersion()).isZero();

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT role, enabled, token_version, password_hash FROM users WHERE id = ?", saved.getId());
        assertThat(row).containsEntry("role", "USER").containsEntry("enabled", true)
                .containsEntry("token_version", 0).containsEntry("password_hash", HASH);
    }

    @Test
    void theEmailIsUnique() {
        String email = uniqueEmail();
        users.saveAndFlush(User.newUser(email, HASH, "First", Role.USER));

        assertThatThrownBy(() -> users.saveAndFlush(User.newUser(email, HASH, "Second", Role.USER)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void findByEmailAndExistsByEmailUseTheStoredEmail() {
        String email = uniqueEmail();
        User saved = users.saveAndFlush(User.newUser(email, HASH, "Finder", Role.USER));

        assertThat(users.findByEmail(email)).get().extracting(User::getId).isEqualTo(saved.getId());
        assertThat(users.existsByEmail(email)).isTrue();
        assertThat(users.existsByEmail(uniqueEmail())).isFalse();
    }

    @Test
    void findAuthViewByIdReturnsOnlyTheFieldsTheFilterNeeds() {
        String email = uniqueEmail();
        User saved = users.saveAndFlush(User.newUser(email, HASH, "Viewer", Role.ADMIN));

        assertThat(users.findAuthViewById(saved.getId()))
                .contains(new AuthUserView(saved.getId(), email, Role.ADMIN, true, 0));
        assertThat(users.findAuthViewById(UUID.randomUUID())).isEmpty();
    }

    @Test
    void incrementTokenVersionAddsExactlyOneAndReportsTheUpdatedRows() {
        User saved = users.saveAndFlush(User.newUser(uniqueEmail(), HASH, "Logout", Role.USER));
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);

        assertThat(users.incrementTokenVersion(saved.getId(), now)).isEqualTo(1);
        assertThat(users.incrementTokenVersion(saved.getId(), now)).isEqualTo(1);

        assertThat(users.findAuthViewById(saved.getId())).get().extracting(AuthUserView::tokenVersion)
                .isEqualTo(2);
        assertThat(users.findById(saved.getId())).get().extracting(User::getUpdatedAt).isEqualTo(now);
        assertThat(users.incrementTokenVersion(UUID.randomUUID(), now)).isZero();
    }

    @Test
    void concurrentIncrementsAreNeverLost() throws Exception {
        User saved = users.saveAndFlush(User.newUser(uniqueEmail(), HASH, "Concurrent", Role.USER));
        int increments = 20;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < increments; i++) {
                tasks.add(() -> users.incrementTokenVersion(saved.getId(), Instant.now()));
            }
            for (Future<Integer> result : pool.invokeAll(tasks)) {
                assertThat(result.get()).isEqualTo(1);
            }
        } finally {
            pool.shutdown();
        }

        assertThat(users.findAuthViewById(saved.getId())).get().extracting(AuthUserView::tokenVersion)
                .isEqualTo(increments);
    }

    @Test
    void passwordChangeUpdatesTheHashAndRevokesTokensInOneStatement() {
        User saved = users.saveAndFlush(User.newUser(uniqueEmail(), HASH, "Changer", Role.USER));
        String newHash = "$2a$10$zyxwvutsrqponmlkjihgfeO5Yl0rB5dWmTq7v8b8l4oQm0Zs1u2Ra";

        assertThat(users.updatePasswordAndIncrementTokenVersion(saved.getId(), newHash, Instant.now()))
                .isEqualTo(1);

        User reloaded = users.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.getPasswordHash()).isEqualTo(newHash);
        assertThat(reloaded.getTokenVersion()).isEqualTo(1);
        assertThat(users.updatePasswordAndIncrementTokenVersion(UUID.randomUUID(), newHash, Instant.now()))
                .isZero();
    }

    @Test
    void toStringNeverContainsThePasswordHash() {
        User user = User.newUser(uniqueEmail(), HASH, "Secret", Role.USER);

        assertThat(user.toString()).doesNotContain(HASH).doesNotContain("$2a$");
    }
}
