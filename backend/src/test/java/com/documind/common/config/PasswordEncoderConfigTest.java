package com.documind.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

class PasswordEncoderConfigTest {

    private final PasswordEncoder encoder = new PasswordEncoderConfig().passwordEncoder();

    @Test
    void usesBcryptWithCost10AndARandomSalt() {
        String first = encoder.encode("abcdefg1");
        String second = encoder.encode("abcdefg1");

        assertThat(first).startsWith("$2a$10$").hasSize(60);
        assertThat(second).isNotEqualTo(first);                  // different salt each time
        assertThat(encoder.matches("abcdefg1", first)).isTrue();
        assertThat(encoder.matches("abcdefg2", first)).isFalse();
    }
}
