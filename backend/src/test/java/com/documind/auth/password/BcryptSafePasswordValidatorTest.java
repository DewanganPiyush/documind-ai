package com.documind.auth.password;

import static com.documind.auth.password.BcryptSafePasswordValidator.NO_DIGIT;
import static com.documind.auth.password.BcryptSafePasswordValidator.NO_LETTER;
import static com.documind.auth.password.BcryptSafePasswordValidator.TOO_LONG;
import static com.documind.auth.password.BcryptSafePasswordValidator.TOO_SHORT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Password rules (docs/api-documentation.md §6.3, docs/testing-strategy.md tests 1-2): 8 code points, a letter,
 * a digit (Unicode-aware) and at most 72 UTF-8 bytes, all on the NFC-normalised password.
 *
 * <p>Non-ASCII characters are written as escapes so the test doesn't depend on the source file encoding:
 * {@code \u20AC} = €, {@code \uD83D\uDE00} = 😀 (one code point, 4 UTF-8 bytes, 2 Java chars).
 */
class BcryptSafePasswordValidatorTest {

    private static final String EURO = "\u20AC";                 // 3 bytes in UTF-8
    private static final String EMOJI = "\uD83D\uDE00";          // 4 bytes in UTF-8
    private static final String ASCII_70 = "a".repeat(70);

    private static final ValidatorFactory FACTORY = Validation.buildDefaultValidatorFactory();
    private static final Validator VALIDATOR = FACTORY.getValidator();

    record Holder(@BcryptSafePassword String password) {
    }

    @AfterAll
    static void closeFactory() {
        FACTORY.close();
    }

    /** Every boundary string contains a letter and a digit, so only the byte rule decides. */
    static Stream<Arguments> byteBoundaries() {
        return Stream.of(
                Arguments.of("a1 + 70 ASCII", "a1" + ASCII_70, 72, 72, List.of()),
                Arguments.of("a1 + 70 ASCII + x", "a1" + ASCII_70 + "x", 73, 73, List.of(TOO_LONG)),
                Arguments.of("a1b + 23 euro", "a1b" + EURO.repeat(23), 26, 72, List.of()),
                Arguments.of("a1b + 23 euro + x", "a1b" + EURO.repeat(23) + "x", 27, 73, List.of(TOO_LONG)),
                Arguments.of("a1b2 + 17 emoji", "a1b2" + EMOJI.repeat(17), 21, 72, List.of()),
                Arguments.of("a1b2 + 17 emoji + x", "a1b2" + EMOJI.repeat(17) + "x", 22, 73, List.of(TOO_LONG)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("byteBoundaries")
    void byteLimitIsExactly72Bytes(String name, String password, int codePoints, int bytes, List<String> expected) {
        assertThat(password.codePointCount(0, password.length())).as("code points").isEqualTo(codePoints);
        assertThat(PasswordNormalizer.utf8Length(password)).as("UTF-8 bytes").isEqualTo(bytes);

        assertThat(messages(password)).containsExactlyInAnyOrderElementsOf(expected);
    }

    static Stream<Arguments> letterDigitAndLengthRules() {
        return Stream.of(
                Arguments.of("8 code points (lower boundary)", "abcdefg1", List.of()),
                Arguments.of("7 code points", "abcdef1", List.of(TOO_SHORT)),
                Arguments.of("no digit", "abcdefgh", List.of(NO_DIGIT)),
                Arguments.of("no letter", "12345678", List.of(NO_LETTER)),
                Arguments.of("only euro signs", EURO.repeat(8), List.of(NO_LETTER, NO_DIGIT)),
                Arguments.of("only emoji (8 code points, 16 chars)", EMOJI.repeat(8), List.of(NO_LETTER, NO_DIGIT)),
                Arguments.of("emoji count as one character each", EMOJI.repeat(6) + "a1", List.of()),
                Arguments.of("Latin letter with accent", "\u00E91234567", List.of()),
                Arguments.of("Cyrillic letters", "\u0436".repeat(7) + "1", List.of()),
                Arguments.of("Arabic-Indic digit", "abcdefg\u0661", List.of()),
                Arguments.of("Devanagari digit", "abcdefg\u0967", List.of()),
                Arguments.of("NFD input: 8 code points raw, 7 after NFC", "e\u0301bcdef1", List.of(TOO_SHORT)),
                Arguments.of("NFD input: 9 code points raw, 8 after NFC", "e\u0301bcdefg1", List.of()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("letterDigitAndLengthRules")
    void letterDigitAndLengthRulesUseTheNormalisedPassword(String name, String password, List<String> expected) {
        assertThat(messages(password)).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(BcryptSafePasswordValidator.violationsOf(password)).containsExactlyElementsOf(expected.stream()
                .sorted((a, b) -> order(a) - order(b)).toList());
    }

    @Test
    void nfcAndNfdFormsOfTheSamePasswordNormaliseToIdenticalBytes() {
        String nfd = "e\u0301bcdefg1";
        String nfc = "\u00E9bcdefg1";

        assertThat(nfd).isNotEqualTo(nfc);
        assertThat(PasswordNormalizer.normalize(nfd)).isEqualTo(nfc);
        assertThat(messages(nfd)).isEmpty();
        assertThat(messages(nfc)).isEmpty();
    }

    @Test
    void violationsNameThePasswordFieldAndNeverContainTheValue() {
        String password = "secret!!";      // no digit

        Set<ConstraintViolation<Holder>> violations = VALIDATOR.validate(new Holder(password));

        assertThat(violations).singleElement().satisfies(violation -> {
            assertThat(violation.getPropertyPath().toString()).isEqualTo("password");
            assertThat(violation.getMessage()).isEqualTo(NO_DIGIT).doesNotContain(password);
        });
    }

    @Test
    void nullIsLeftToNotNull() {
        assertThat(VALIDATOR.validate(new Holder(null))).isEmpty();
    }

    @Test
    void violationsOfRejectsNullInput() {
        assertThatThrownBy(() -> BcryptSafePasswordValidator.violationsOf(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("rawPassword must not be null");
    }

    @Test
    void passwordNormalizerNullContractIsExplicit() {
        assertThat(PasswordNormalizer.normalize(null)).isNull();
        assertThatThrownBy(() -> PasswordNormalizer.utf8Length(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("password must not be null");
    }

    private static List<String> messages(String password) {
        return VALIDATOR.validate(new Holder(password)).stream().map(ConstraintViolation::getMessage).toList();
    }

    private static int order(String message) {
        return List.of(TOO_SHORT, NO_LETTER, NO_DIGIT, TOO_LONG).indexOf(message);
    }
}
