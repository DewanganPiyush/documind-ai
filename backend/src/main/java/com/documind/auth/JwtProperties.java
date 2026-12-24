package com.documind.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * JWT settings ({@code documind.security.jwt.*}, docs/architecture.md §2.5.1 and §7).
 *
 * <p>The secret is deliberately <b>not</b> validated with Bean Validation: Spring Boot's startup failure report
 * for a constraint violation prints the offending property value, which would leak the secret into the log.
 * {@link JwtConfig} checks it instead and fails startup with a message that never contains the value.
 *
 * @param secret     Base64-encoded HMAC key from {@code JWT_SECRET}; at least 32 bytes after decoding
 * @param expiration access-token lifetime ({@code JWT_EXPIRATION_MINUTES}, default 60 minutes)
 * @param issuer     {@code iss} claim written and required on every token
 * @param clockSkew  tolerance for {@code exp} when validating, to absorb small clock differences
 */
@Validated
@ConfigurationProperties(prefix = "documind.security.jwt")
public record JwtProperties(
        String secret,
        @NotNull @DefaultValue("60m") Duration expiration,
        @NotBlank @DefaultValue("documind") String issuer,
        @NotNull @DefaultValue("30s") Duration clockSkew) {

    /** Never print the secret (the default record {@code toString} would). */
    @Override
    public String toString() {
        return "JwtProperties[secret=***, expiration=" + expiration + ", issuer=" + issuer
                + ", clockSkew=" + clockSkew + "]";
    }
}
