package com.documind.user;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Optional startup admin-seeding settings ({@code documind.admin.*}, docs/architecture.md §7).
 *
 * <p>Deliberately <b>not</b> annotated with {@code @Validated}: Spring Boot's binding validation failure report
 * can print rejected property values into startup logs. {@link AdminSeeder} validates both fields safely and
 * never logs or includes either value in exception messages.
 *
 * @param email    optional initial admin email ({@code ADMIN_EMAIL})
 * @param password optional initial admin password ({@code ADMIN_PASSWORD})
 */
@ConfigurationProperties(prefix = "documind.admin")
public record AdminSeedProperties(String email, String password) {

    /** Never print the configured email or password (the default record {@code toString} would). */
    @Override
    public String toString() {
        return "AdminSeedProperties[email=" + mask(email) + ", password=" + mask(password) + "]";
    }

    private static String mask(String value) {
        return value == null || value.isBlank() ? "<unset>" : "***";
    }
}
