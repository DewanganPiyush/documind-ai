package com.documind.user;

import com.documind.auth.password.BcryptSafePasswordValidator;
import com.documind.auth.password.PasswordNormalizer;
import com.documind.common.persistence.DatabaseConstraints;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Optionally creates one initial {@code ADMIN} account at startup when both {@code ADMIN_EMAIL} and
 * {@code ADMIN_PASSWORD} are set (docs/architecture.md §7).
 *
 * <p>This runner is deliberately <b>not</b> {@code @Transactional}:
 * <ul>
 *   <li>{@link UserRepository#existsByEmail(String)} runs in its own short read-only transaction.</li>
 *   <li>BCrypt hashing runs outside any database transaction.</li>
 *   <li>{@link AdminAccountCreator#create(String, String)} runs in its own write transaction on a separate bean.
 *       If two instances race and the second hits {@code uk_users_email}, that transaction rolls back completely
 *       before this class catches the exception, so no outer transaction is ever marked rollback-only.</li>
 * </ul>
 *
 * <p>Existing accounts are never modified (regardless of role or enabled state). Configured email and password
 * values are never logged or included in exception messages.
 */
@Component
public class AdminSeeder implements ApplicationRunner {

    static final String EMAIL_CONSTRAINT = "uk_users_email";

    private static final Logger log = LoggerFactory.getLogger(AdminSeeder.class);

    private final AdminSeedProperties properties;
    private final UserRepository users;
    private final AdminAccountCreator creator;
    private final PasswordEncoder passwordEncoder;
    private final Validator validator;

    public AdminSeeder(AdminSeedProperties properties, UserRepository users, AdminAccountCreator creator,
            PasswordEncoder passwordEncoder, Validator validator) {
        this.properties = properties;
        this.users = users;
        this.creator = creator;
        this.passwordEncoder = passwordEncoder;
        this.validator = validator;
    }

    @Override
    public void run(ApplicationArguments args) {
        boolean hasEmail = properties.email() != null && !properties.email().isBlank();
        boolean hasPassword = properties.password() != null && !properties.password().isBlank();

        if (!hasEmail && !hasPassword) {
            log.info("Admin seeding not configured");
            return;
        }
        if (hasEmail != hasPassword) {
            String set = hasEmail ? "ADMIN_EMAIL" : "ADMIN_PASSWORD";
            String missing = hasEmail ? "ADMIN_PASSWORD" : "ADMIN_EMAIL";
            throw new IllegalStateException("Admin seeding requires both ADMIN_EMAIL and ADMIN_PASSWORD, or neither. "
                    + "Only " + set + " is set; " + missing + " is missing.");
        }

        String email = EmailNormalizer.normalize(properties.email());
        if (!validator.validate(new ValidatedEmail(email)).isEmpty()) {
            throw new IllegalStateException(
                    "ADMIN_EMAIL is not a valid email address (must be well-formed and at most 255 characters)");
        }

        // Presence is already verified above, satisfying BcryptSafePasswordValidator.violationsOf's non-null contract.
        List<String> passwordViolations = BcryptSafePasswordValidator.violationsOf(properties.password());
        if (!passwordViolations.isEmpty()) {
            throw new IllegalStateException(
                    "ADMIN_PASSWORD does not meet the password rules: " + String.join("; ", passwordViolations));
        }

        if (users.existsByEmail(email)) {
            log.info("Admin seeding skipped: configured account already exists and was not modified");
            return;
        }

        String passwordHash = passwordEncoder.encode(PasswordNormalizer.normalize(properties.password()));
        try {
            User created = creator.create(email, passwordHash);
            log.info("Seeded initial ADMIN account {}", created.getId());
        } catch (DataIntegrityViolationException e) {
            if (DatabaseConstraints.isViolationOf(e, EMAIL_CONSTRAINT)) {
                log.info("Admin seeding skipped: configured account already exists and was not modified");
                return;
            }
            throw e;
        }
    }

    /** Reuses the exact Jakarta {@code @Email @Size(max = 255)} constraints from {@code RegisterRequest}. */
    private record ValidatedEmail(@Email @Size(max = 255) String value) {
    }
}
