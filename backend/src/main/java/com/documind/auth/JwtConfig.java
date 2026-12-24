package com.documind.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * Signing key, encoder and decoder for access tokens, using Spring Security's Nimbus-based implementations
 * (docs/architecture.md, D7 and §2.5.1).
 *
 * <ul>
 *   <li><b>Key:</b> {@code JWT_SECRET}, Base64-decoded, at least 32 bytes (256 bits, the minimum for HS256).
 *       Missing, invalid or too short → startup fails with a clear message that never contains the value.</li>
 *   <li><b>Algorithm pinned to HS256</b> for signing and verification. Tokens with {@code alg=none} or any other
 *       algorithm (e.g. HS512) are rejected, which blocks algorithm-confusion attacks.</li>
 *   <li><b>Validators:</b> {@code exp} is required and checked with a 30 s clock skew; {@code iss} must match.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class JwtConfig {

    static final int MIN_SECRET_BYTES = 32;

    /** One shared clock, so tests can fix time for token issuing and validation alike. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    SecretKey jwtSigningKey(JwtProperties properties) {
        return hmacKey(properties.secret());
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey jwtSigningKey) {
        return NimbusJwtEncoder.withSecretKey(jwtSigningKey).algorithm(MacAlgorithm.HS256).build();
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey jwtSigningKey, JwtProperties properties, Clock clock) {
        validateDurations(properties);
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(jwtSigningKey)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();

        JwtTimestampValidator timestamps = new JwtTimestampValidator(properties.clockSkew());
        timestamps.setClock(clock);
        timestamps.setAllowEmptyExpiryClaim(false);           // a token without exp would never expire
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                timestamps,
                new JwtClaimValidator<Instant>(JwtClaimNames.EXP, Objects::nonNull),
                new JwtIssuerValidator(properties.issuer())));
        return decoder;
    }

    /**
     * Decodes and checks the configured secret. Error messages name the variable and the rule, never the value.
     */
    static SecretKey hmacKey(String base64Secret) {
        if (base64Secret == null || base64Secret.isBlank()) {
            throw new IllegalStateException("JWT_SECRET is required: set it to a Base64-encoded key of at least "
                    + MIN_SECRET_BYTES + " bytes (e.g. the output of 'openssl rand -base64 48')");
        }
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(base64Secret.strip());
        } catch (IllegalArgumentException e) {
            // e is not attached as cause: its message could quote part of the input
            throw new IllegalStateException("JWT_SECRET is not valid Base64");
        }
        if (keyBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("JWT_SECRET is too short: it must decode to at least " + MIN_SECRET_BYTES
                    + " bytes (256 bits) for HS256, but decodes to " + keyBytes.length + " bytes");
        }
        return new SecretKeySpec(keyBytes, "HmacSHA256");
    }

    private static void validateDurations(JwtProperties properties) {
        if (properties.expiration().isNegative() || properties.expiration().isZero()) {
            throw new IllegalStateException("documind.security.jwt.expiration must be positive");
        }
        if (properties.clockSkew().isNegative() || properties.clockSkew().compareTo(Duration.ofMinutes(5)) > 0) {
            throw new IllegalStateException("documind.security.jwt.clock-skew must be between 0 and 5 minutes");
        }
    }
}
