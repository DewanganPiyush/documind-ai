package com.documind.user;

import java.util.Locale;

/**
 * The one place that defines how emails are compared: surrounding whitespace removed, lower-cased.
 * Used for registration, login and admin seeding, so {@code Piyush@Example.com} and {@code piyush@example.com}
 * are the same account. {@link Locale#ROOT} avoids locale-specific rules (e.g. the Turkish dotless "i").
 */
public final class EmailNormalizer {

    private EmailNormalizer() {
    }

    /** @return the normalised email, or {@code null} for {@code null} input */
    public static String normalize(String email) {
        return email == null ? null : email.strip().toLowerCase(Locale.ROOT);
    }
}
