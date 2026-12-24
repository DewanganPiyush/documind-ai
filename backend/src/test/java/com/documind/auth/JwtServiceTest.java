package com.documind.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.documind.common.exception.ErrorCode;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.util.Base64URL;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;
import java.util.function.UnaryOperator;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;

/**
 * {@link JwtService} with the real Nimbus encoder/decoder from {@link JwtConfig} and a fixed clock
 * (docs/testing-strategy.md tests #3 and #16, docs/architecture.md §2.5.1).
 *
 * <p>Attack tokens are built directly with the Nimbus library, so each one differs from a valid token in exactly
 * one aspect (algorithm, key, issuer, claim...).
 */
class JwtServiceTest {

    /** Test-only key: Base64 of a 64-byte ASCII text, long enough to also sign an HS512 attack token with it. */
    private static final String SECRET =
            "dW5pdC10ZXN0LW9ubHktaHMta2V5LTY0LWJ5dGVzLWxvbmctZm9yLWhzMjU2LWFuZC1oczUxMi10ZXN0cy0wMQ==";
    private static final byte[] KEY_BYTES = Base64.getDecoder().decode(SECRET);
    private static final byte[] OTHER_KEY_BYTES =
            "other-key-that-is-at-least-thirty-two-bytes!".getBytes(java.nio.charset.StandardCharsets.US_ASCII);

    private static final Instant NOW = Instant.parse("2026-12-24T02:00:00Z");
    private static final UUID USER_ID = UUID.fromString("7b1e2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d");

    private final JwtProperties properties =
            new JwtProperties(SECRET, Duration.ofMinutes(60), "documind", Duration.ofSeconds(30));
    private final JwtConfig config = new JwtConfig();
    private final SecretKey key = JwtConfig.hmacKey(SECRET);

    // --- valid tokens -----------------------------------------------------------------------------------------

    @Test
    void anIssuedTokenDecodesToTheSameIdentity() {
        JwtService.IssuedToken token = serviceAt(NOW).issueToken(USER_ID, 3);

        JwtService.DecodedToken decoded = serviceAt(NOW).decode(token.value());

        assertThat(decoded.userId()).isEqualTo(USER_ID);
        assertThat(decoded.tokenVersion()).isEqualTo(3);
        assertThat(decoded.tokenId()).isEqualTo(token.tokenId());
        assertThat(token.expiresInSeconds()).isEqualTo(3600);
    }

    @Test
    void theTokenIsHs256AndCarriesExactlyTheDocumentedClaims() throws Exception {
        String token = serviceAt(NOW).issueToken(USER_ID, 0).value();

        SignedJWT parsed = SignedJWT.parse(token);
        JWTClaimsSet claims = parsed.getJWTClaimsSet();
        assertThat(parsed.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.HS256);
        assertThat(parsed.getHeader().getType()).isEqualTo(JOSEObjectType.JWT);
        assertThat(claims.getClaims().keySet()).containsExactlyInAnyOrder("sub", "ver", "iat", "exp", "iss", "jti");
        assertThat(claims.getSubject()).isEqualTo(USER_ID.toString());
        assertThat(claims.getIssuer()).isEqualTo("documind");
        assertThat(claims.getIssueTime().toInstant()).isEqualTo(NOW);
        assertThat(claims.getExpirationTime().toInstant()).isEqualTo(NOW.plusSeconds(3600));
        assertThat(claims.getLongClaim("ver")).isZero();
    }

    @Test
    void everyTokenGetsItsOwnJti() {
        JwtService service = serviceAt(NOW);

        assertThat(service.issueToken(USER_ID, 0).tokenId()).isNotEqualTo(service.issueToken(USER_ID, 0).tokenId());
    }

    @Test
    void theIssuedTokenIsNeverPrinted() {
        JwtService.IssuedToken token = serviceAt(NOW).issueToken(USER_ID, 0);

        assertThat(token.toString()).doesNotContain(token.value());
    }

    // --- expiry and clock skew --------------------------------------------------------------------------------

    @Test
    void aTokenIsStillAcceptedWithinTheClockSkewAfterExpiry() {
        String token = serviceAt(NOW).issueToken(USER_ID, 0).value();

        assertThat(serviceAt(NOW.plusSeconds(3600 + 20)).decode(token).userId()).isEqualTo(USER_ID);
    }

    @Test
    void aTokenIsRejectedOnceExpiredBeyondTheClockSkew() {
        String token = serviceAt(NOW).issueToken(USER_ID, 0).value();

        assertInvalid(serviceAt(NOW.plusSeconds(3600 + 31)), token);
    }

    @Test
    void aTokenWithoutExpiryIsRejected() throws Exception {
        assertInvalid(signed(JWSAlgorithm.HS256, KEY_BYTES, claims(b -> b.expirationTime(null))));
    }

    // --- tampering, keys and algorithms -----------------------------------------------------------------------

    @Test
    void aTamperedPayloadIsRejected() throws Exception {
        String original = signed(JWSAlgorithm.HS256, KEY_BYTES, claims(b -> b));
        String[] parts = original.split("\\.");
        String forgedPayload = claims(b -> b.claim("ver", 99)).toPayload().toBase64URL().toString();
        String tampered = parts[0] + "." + forgedPayload + "." + parts[2];

        assertInvalid(tampered);
    }

    @Test
    void aTokenSignedWithAnotherKeyIsRejected() throws Exception {
        assertInvalid(signed(JWSAlgorithm.HS256, OTHER_KEY_BYTES, claims(b -> b)));
    }

    @Test
    void anUnsignedAlgNoneTokenIsRejected() {
        String unsigned = new PlainJWT(claims(b -> b)).serialize();

        assertInvalid(unsigned);
    }

    @Test
    void anHs512TokenIsRejectedEvenWithTheCorrectKey() throws Exception {
        assertInvalid(signed(JWSAlgorithm.HS512, KEY_BYTES, claims(b -> b)));
    }

    @Test
    void aValidSignatureWithAForgedAlgHeaderIsRejected() throws Exception {
        String hs256 = signed(JWSAlgorithm.HS256, KEY_BYTES, claims(b -> b));
        String[] parts = hs256.split("\\.");
        String noneHeader = Base64URL.encode("{\"alg\":\"none\"}").toString();

        assertInvalid(noneHeader + "." + parts[1] + "." + parts[2]);
    }

    // --- claims -----------------------------------------------------------------------------------------------

    @Test
    void aWrongIssuerIsRejected() throws Exception {
        assertInvalid(signed(JWSAlgorithm.HS256, KEY_BYTES, claims(b -> b.issuer("someone-else"))));
    }

    @Test
    void aMissingVersionClaimIsRejected() throws Exception {
        assertInvalid(signed(JWSAlgorithm.HS256, KEY_BYTES, claims(b -> b.claim("ver", null))));
    }

    @Test
    void aNonNumericOrNegativeVersionClaimIsRejected() throws Exception {
        assertInvalid(signed(JWSAlgorithm.HS256, KEY_BYTES, claims(b -> b.claim("ver", "0"))));
        assertInvalid(signed(JWSAlgorithm.HS256, KEY_BYTES, claims(b -> b.claim("ver", -1))));
        assertInvalid(signed(JWSAlgorithm.HS256, KEY_BYTES, claims(b -> b.claim("ver", 1.5))));
    }

    @Test
    void aSubjectThatIsNotAUuidIsRejected() throws Exception {
        assertInvalid(signed(JWSAlgorithm.HS256, KEY_BYTES, claims(b -> b.subject("admin"))));
        assertInvalid(signed(JWSAlgorithm.HS256, KEY_BYTES, claims(b -> b.subject(null))));
    }

    @Test
    void aCorrectlyBuiltExternalTokenIsAccepted() throws Exception {
        // Control case for the attack tokens above: same builder, nothing changed.
        String token = signed(JWSAlgorithm.HS256, KEY_BYTES, claims(b -> b));

        assertThat(serviceAt(NOW).decode(token).userId()).isEqualTo(USER_ID);
    }

    @Test
    void garbageAndEmptyTokensAreRejected() {
        assertInvalid("not-a-jwt");
        assertInvalid("a.b.c");
        assertInvalid("");
        assertInvalid(null);
    }

    // --- helpers ----------------------------------------------------------------------------------------------

    private JwtService serviceAt(Instant instant) {
        Clock clock = Clock.fixed(instant, ZoneOffset.UTC);
        return new JwtService(config.jwtEncoder(key), config.jwtDecoder(key, properties, clock), properties, clock);
    }

    private void assertInvalid(String token) {
        assertInvalid(serviceAt(NOW), token);
    }

    private static void assertInvalid(JwtService service, String token) {
        TokenAuthenticationException e =
                catchThrowableOfType(TokenAuthenticationException.class, () -> service.decode(token));
        assertThat(e).as("token should be rejected").isNotNull();
        assertThat(e.errorCode()).isEqualTo(ErrorCode.TOKEN_INVALID);
        if (token != null && !token.isEmpty()) {
            assertThat(e.getMessage()).doesNotContain(token);
        }
    }

    /** Valid claims as JwtService would issue them, modified by {@code change}. */
    private static JWTClaimsSet claims(UnaryOperator<JWTClaimsSet.Builder> change) {
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .subject(USER_ID.toString())
                .claim("ver", 0)
                .issueTime(Date.from(NOW))
                .expirationTime(Date.from(NOW.plusSeconds(3600)))
                .issuer("documind")
                .jwtID(UUID.randomUUID().toString());
        return change.apply(builder).build();
    }

    private static String signed(JWSAlgorithm algorithm, byte[] keyBytes, JWTClaimsSet claims) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(algorithm).type(JOSEObjectType.JWT).build(), claims);
        jwt.sign(new MACSigner(keyBytes));
        return jwt.serialize();
    }
}
