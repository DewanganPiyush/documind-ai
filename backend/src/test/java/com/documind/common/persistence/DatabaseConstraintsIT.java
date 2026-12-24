package com.documind.common.persistence;

import static com.documind.support.TestData.uniqueEmail;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.documind.support.AbstractIntegrationTest;
import com.documind.user.Role;
import com.documind.user.User;
import com.documind.user.UserRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * {@link DatabaseConstraints} against real PostgreSQL errors: only a violation of the named constraint matches.
 */
class DatabaseConstraintsIT extends AbstractIntegrationTest {

    private static final String EMAIL_CONSTRAINT = "uk_users_email";
    private static final String HASH = "$2a$10$abcdefghijklmnopqrstuuJ8tSxk0X1P0.mm4M8m2Wn8Vd3w2bF1e";

    @Autowired
    UserRepository users;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void duplicateEmailThroughJpaIsTheEmailConstraint() {
        String email = uniqueEmail();
        users.saveAndFlush(User.newUser(email, HASH, "First", Role.USER));

        DataIntegrityViolationException e = catchThrowableOfType(DataIntegrityViolationException.class,
                () -> users.saveAndFlush(User.newUser(email, HASH, "Second", Role.USER)));

        assertThat(DatabaseConstraints.isViolationOf(e, EMAIL_CONSTRAINT)).isTrue();
    }

    @Test
    void duplicateEmailThroughPlainJdbcIsTheEmailConstraint() {
        String email = uniqueEmail();
        insertUser(email, "USER", "First");

        DataIntegrityViolationException e = catchThrowableOfType(DataIntegrityViolationException.class,
                () -> insertUser(email, "USER", "Second"));

        assertThat(DatabaseConstraints.isViolationOf(e, EMAIL_CONSTRAINT)).isTrue();
    }

    @Test
    void aCheckViolationIsNotTheEmailConstraint() {
        DataIntegrityViolationException e = catchThrowableOfType(DataIntegrityViolationException.class,
                () -> insertUser(uniqueEmail(), "SUPERUSER", "Invalid role"));

        assertThat(DatabaseConstraints.isViolationOf(e, EMAIL_CONSTRAINT)).isFalse();
    }

    @Test
    void aNotNullViolationIsNotTheEmailConstraint() {
        DataIntegrityViolationException e = catchThrowableOfType(DataIntegrityViolationException.class,
                () -> insertUser(uniqueEmail(), "USER", null));

        assertThat(DatabaseConstraints.isViolationOf(e, EMAIL_CONSTRAINT)).isFalse();
    }

    @Test
    void anotherUniqueConstraintIsRecognisedByItsOwnNameOnly() {
        String provider = "ct-" + UUID.randomUUID();                 // provider is VARCHAR(50)
        insertEmbeddingProfile(provider);

        DataIntegrityViolationException e = catchThrowableOfType(DataIntegrityViolationException.class,
                () -> insertEmbeddingProfile(provider));

        assertThat(DatabaseConstraints.isViolationOf(e, EMAIL_CONSTRAINT)).isFalse();
        assertThat(DatabaseConstraints.isViolationOf(e, "uk_embedding_profiles_identity")).isTrue();
    }

    private void insertUser(String email, String role, String fullName) {
        jdbc.update("INSERT INTO users (email, password_hash, full_name, role) VALUES (?, ?, ?, ?)",
                email, HASH, fullName, role);
    }

    private void insertEmbeddingProfile(String provider) {
        jdbc.update("""
                INSERT INTO embedding_profiles (provider, model_name, dimensions,
                       document_preprocessing_version, query_preprocessing_version)
                VALUES (?, 'test-model', 768, 'doc-test', 'query-test')
                """, provider);
    }
}
