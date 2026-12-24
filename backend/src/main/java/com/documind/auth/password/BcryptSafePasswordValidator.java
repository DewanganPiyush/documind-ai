package com.documind.auth.password;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Checks {@link BcryptSafePassword}. The password is normalised to NFC first, then four rules are evaluated on
 * that one normalised string, so the result never depends on how the keyboard encoded the input.
 *
 * <p>The rules are also available as {@link #violationsOf(String)} for code that validates a password outside
 * Bean Validation (for example admin seeding at startup).
 *
 * <p>Messages are fixed texts and never contain the submitted password.
 */
public class BcryptSafePasswordValidator implements ConstraintValidator<BcryptSafePassword, String> {

    static final int MIN_CODE_POINTS = 8;

    public static final String TOO_SHORT = "Password must be at least 8 characters long";
    public static final String NO_LETTER = "Password must contain at least one letter";
    public static final String NO_DIGIT = "Password must contain at least one digit";
    public static final String TOO_LONG =
            "Password must be at most 72 bytes in UTF-8 (fewer characters if it contains accented letters or emoji)";

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        if (value == null) {
            return true;                                     // @NotNull decides whether a value is required
        }
        List<String> violations = violationsOf(value);
        if (violations.isEmpty()) {
            return true;
        }
        context.disableDefaultConstraintViolation();
        for (String message : violations) {
            context.buildConstraintViolationWithTemplate(message).addConstraintViolation();
        }
        return false;
    }

    /**
     * Validates all four password rules on the NFC-normalised password.
     *
     * @param rawPassword the password as submitted (not yet normalised); must not be {@code null}
     * @return the messages of all failed rules, in a fixed order; empty if the password is valid
     * @throws NullPointerException if {@code rawPassword} is {@code null}; callers must verify presence before
     *                              calling (for example via {@code @NotNull} in Bean Validation or startup
     *                              configuration validation in admin seeding)
     */
    public static List<String> violationsOf(String rawPassword) {
        Objects.requireNonNull(rawPassword, "rawPassword must not be null");
        String password = PasswordNormalizer.normalize(rawPassword);
        List<String> violations = new ArrayList<>();
        // codePointCount, not length(): an emoji is one character for the user but two Java chars
        if (password.codePointCount(0, password.length()) < MIN_CODE_POINTS) {
            violations.add(TOO_SHORT);
        }
        // Character.isLetter(int) / isDigit(int) are Unicode-aware: é, ж, अ are letters; ١ and १ are digits
        if (password.codePoints().noneMatch(Character::isLetter)) {
            violations.add(NO_LETTER);
        }
        if (password.codePoints().noneMatch(Character::isDigit)) {
            violations.add(NO_DIGIT);
        }
        if (PasswordNormalizer.utf8Length(password) > PasswordNormalizer.MAX_BCRYPT_BYTES) {
            violations.add(TOO_LONG);
        }
        return violations;
    }
}
