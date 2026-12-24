package com.documind.auth.password;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Objects;

/**
 * Unicode normalisation for passwords (docs/api-documentation.md §6.3).
 *
 * <p>Why: {@code é} can be typed as one code point (U+00E9) or as {@code e} + a combining accent (U+0065 U+0301),
 * depending on the keyboard and operating system. Both look identical but are different bytes, so without
 * normalisation the same password would produce different BCrypt hashes. Every password is converted to NFC
 * before it is validated, hashed or compared: at registration, at login and on password change.
 */
public final class PasswordNormalizer {

    /** BCrypt only processes the first 72 UTF-8 bytes; Spring's encoder throws for longer input. */
    public static final int MAX_BCRYPT_BYTES = 72;

    private PasswordNormalizer() {
    }

    /** @return the NFC form, or {@code null} for {@code null} input */
    public static String normalize(String rawPassword) {
        return rawPassword == null ? null : Normalizer.normalize(rawPassword, Normalizer.Form.NFC);
    }

    /**
     * Number of bytes in UTF-8, the unit BCrypt's 72-byte limit is measured in.
     *
     * @param password the password to measure; must not be {@code null}
     * @throws NullPointerException if {@code password} is {@code null}
     */
    public static int utf8Length(String password) {
        Objects.requireNonNull(password, "password must not be null");
        return password.getBytes(StandardCharsets.UTF_8).length;
    }
}
