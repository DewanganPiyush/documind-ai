package com.documind.auth;

import com.documind.common.exception.ErrorCode;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.stereotype.Service;

/**
 * Issues and reads access tokens. The only class that knows the claim names (docs/architecture.md §2.5.1).
 *
 * <p>Claims: {@code sub} (user ID), {@code ver} ({@code users.token_version}), {@code iat}, {@code exp},
 * {@code iss} and {@code jti} (random, only used to correlate log lines). There is deliberately no email and no
 * role: the role is read from the database on every request, so demoting or disabling a user takes effect
 * immediately instead of when the token expires.
 */
@Service
public class JwtService {

    public static final String VERSION_CLAIM = "ver";

    private final JwtEncoder encoder;
    private final JwtDecoder decoder;
    private final JwtProperties properties;
    private final Clock clock;

    public JwtService(JwtEncoder encoder, JwtDecoder decoder, JwtProperties properties, Clock clock) {
        this.encoder = encoder;
        this.decoder = decoder;
        this.properties = properties;
        this.clock = clock;
    }

    /** A signed token for the user, valid for the configured lifetime from now. */
    public IssuedToken issueToken(UUID userId, int tokenVersion) {
        Instant issuedAt = clock.instant();
        Instant expiresAt = issuedAt.plus(properties.expiration());
        String tokenId = UUID.randomUUID().toString();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .subject(userId.toString())
                .claim(VERSION_CLAIM, tokenVersion)
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .issuer(properties.issuer())
                .id(tokenId)
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).type("JWT").build();
        String value = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new IssuedToken(value, properties.expiration().toSeconds(), tokenId);
    }

    /**
     * Verifies signature (HS256 only), {@code exp} (with clock skew) and {@code iss}, then reads {@code sub} and
     * {@code ver}.
     *
     * @throws TokenAuthenticationException with {@code TOKEN_INVALID} for any problem; callers handle one
     *                                      exception type, whatever the cause
     */
    public DecodedToken decode(String token) {
        if (token == null || token.isBlank()) {
            throw invalid("empty token", null);
        }
        Jwt jwt;
        try {
            jwt = decoder.decode(token);
        } catch (JwtException e) {
            throw invalid("token rejected: " + e.getClass().getSimpleName(), e);
        }
        return new DecodedToken(userIdOf(jwt), versionOf(jwt), jwt.getId());
    }

    private static UUID userIdOf(Jwt jwt) {
        String subject = jwt.getSubject();
        if (subject == null) {
            throw invalid("missing sub claim", null);
        }
        try {
            return UUID.fromString(subject);
        } catch (IllegalArgumentException e) {
            throw invalid("sub claim is not a UUID", null);
        }
    }

    /** {@code ver} must be a whole, non-negative JSON number (strings such as "0" are rejected). */
    private static int versionOf(Jwt jwt) {
        Object version = jwt.getClaims().get(VERSION_CLAIM);
        if (!(version instanceof Number number)) {
            throw invalid("missing or non-numeric ver claim", null);
        }
        long value = number.longValue();
        if (number.doubleValue() != value || value < 0 || value > Integer.MAX_VALUE) {
            throw invalid("ver claim out of range", null);
        }
        return (int) value;
    }

    private static TokenAuthenticationException invalid(String logMessage, Throwable cause) {
        return new TokenAuthenticationException(ErrorCode.TOKEN_INVALID, logMessage, cause);
    }

    /**
     * @param value            the compact JWT
     * @param expiresInSeconds lifetime, returned to the client as {@code expiresIn}
     * @param tokenId          the {@code jti}, for log correlation only
     */
    public record IssuedToken(String value, long expiresInSeconds, String tokenId) {

        @Override
        public String toString() {
            return "IssuedToken[value=***, expiresInSeconds=" + expiresInSeconds + ", tokenId=" + tokenId + "]";
        }
    }

    /** The verified identity claims of a token. */
    public record DecodedToken(UUID userId, int tokenVersion, String tokenId) {
    }
}
