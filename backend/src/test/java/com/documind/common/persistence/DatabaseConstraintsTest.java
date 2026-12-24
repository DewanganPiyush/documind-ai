package com.documind.common.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class DatabaseConstraintsTest {

    @Test
    void recognisesTheConstraintNamedByHibernate() {
        DataIntegrityViolationException e = viaHibernate("uk_users_email", "23505");

        assertThat(DatabaseConstraints.isViolationOf(e, "uk_users_email")).isTrue();
        assertThat(DatabaseConstraints.isViolationOf(e, "UK_USERS_EMAIL")).isTrue();
    }

    @Test
    void aDifferentConstraintNamedByHibernateIsNotAMatch() {
        DataIntegrityViolationException e = viaHibernate("ck_users_role", "23514");

        assertThat(DatabaseConstraints.isViolationOf(e, "uk_users_email")).isFalse();
    }

    @Test
    void recognisesAPostgresUniqueViolationFromPlainJdbc() {
        SQLException sql = new SQLException(
                "ERROR: duplicate key value violates unique constraint \"uk_users_email\"", "23505");

        assertThat(DatabaseConstraints.isViolationOf(new DataIntegrityViolationException("dup", sql),
                "uk_users_email")).isTrue();
    }

    @Test
    void otherSqlStatesAreNeverAMatch() {
        // A CHECK violation whose message happens to mention the name is still not a unique violation
        SQLException sql = new SQLException("check failed near \"uk_users_email\"", "23514");

        assertThat(DatabaseConstraints.isViolationOf(new DataIntegrityViolationException("x", sql),
                "uk_users_email")).isFalse();
    }

    @Test
    void anExceptionWithoutDatabaseCauseIsNotAMatch() {
        assertThat(DatabaseConstraints.isViolationOf(new DataIntegrityViolationException("x"), "uk_users_email"))
                .isFalse();
    }

    private static DataIntegrityViolationException viaHibernate(String constraint, String sqlState) {
        SQLException sql = new SQLException("violation", sqlState);
        return new DataIntegrityViolationException("x", new ConstraintViolationException("x", sql, constraint));
    }
}
