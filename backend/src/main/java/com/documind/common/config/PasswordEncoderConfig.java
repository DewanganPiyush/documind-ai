package com.documind.common.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Password hashing with BCrypt (deliberately slow, salted automatically).
 *
 * <p>Cost 10 for v1: about 60-100 ms per hash on a laptop, which keeps login responsive and tests fast.
 * Each +1 doubles the work. The value is written out explicitly so it is visible and a one-line change.
 */
@Configuration(proxyBeanMethods = false)
public class PasswordEncoderConfig {

    static final int BCRYPT_STRENGTH = 10;

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(BCRYPT_STRENGTH);
    }
}
