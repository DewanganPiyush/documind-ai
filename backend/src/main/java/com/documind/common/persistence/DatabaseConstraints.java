package com.documind.common.persistence;

import java.sql.SQLException;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Identifies <i>which</i> database constraint caused a {@link DataIntegrityViolationException}.
 *
 * <p>Why this matters: code that expects one specific violation (for example "email already registered",
 * constraint {@code uk_users_email}) must not swallow a different one. A NOT NULL or CHECK failure, or another
 * unique constraint, is a real bug and has to surface as an error.
 */
public final class DatabaseConstraints {

    /** PostgreSQL SQLState for {@code unique_violation}. */
    static final String UNIQUE_VIOLATION = "23505";

    private DatabaseConstraints() {
    }

    /**
     * @return {@code true} only if the cause chain shows a violation of exactly {@code constraintName}:
     *         either Hibernate reports that constraint name (JPA path), or the JDBC driver reports a PostgreSQL
     *         unique violation whose message names it (plain JDBC path, e.g. {@code JdbcTemplate})
     */
    public static boolean isViolationOf(DataIntegrityViolationException exception, String constraintName) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException hibernate && hibernate.getConstraintName() != null) {
                return hibernate.getConstraintName().equalsIgnoreCase(constraintName);
            }
            if (cause instanceof SQLException sql && UNIQUE_VIOLATION.equals(sql.getSQLState())) {
                String message = sql.getMessage();
                return message != null && message.contains("\"" + constraintName + "\"");
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }
}
