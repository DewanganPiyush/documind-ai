package com.documind.user;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Locale;
import org.junit.jupiter.api.Test;

class EmailNormalizerTest {

    @Test
    void stripsWhitespaceAndLowerCases() {
        assertThat(EmailNormalizer.normalize("  Piyush@Example.COM \t")).isEqualTo("piyush@example.com");
    }

    @Test
    void nullStaysNull() {
        assertThat(EmailNormalizer.normalize(null)).isNull();
    }

    @Test
    void isIndependentOfTheDefaultLocale() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));      // Turkish: "I".toLowerCase() would be "ı"
            assertThat(EmailNormalizer.normalize("ADMIN@EXAMPLE.COM")).isEqualTo("admin@example.com");
        } finally {
            Locale.setDefault(original);
        }
    }
}
