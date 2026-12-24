package com.documind.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.documind.auth.dto.LoginRequest;
import com.documind.auth.dto.LoginResponse;
import com.documind.auth.dto.RegisterRequest;
import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;
import com.documind.user.Role;
import com.documind.user.User;
import com.documind.user.UserRepository;
import com.documind.user.dto.UserResponse;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;

/** Registration, login and logout rules without Spring or a database. */
class AuthServiceTest {

    private static final String DUMMY_HASH = "$2a$10$dummy";
    private static final String USER_HASH = "$2a$10$user";
    private static final UUID USER_ID = UUID.fromString("7b1e2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d");
    private static final Instant NOW = Instant.parse("2026-12-24T04:00:00Z");

    private final UserRepository users = mock(UserRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final JwtService jwtService = mock(JwtService.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private AuthService service;

    @BeforeEach
    void createService() {
        when(encoder.encode(startsWith("dummy-"))).thenReturn(DUMMY_HASH);
        service = new AuthService(users, encoder, jwtService, clock);
        clearInvocations(encoder);                       // ignore the dummy-hash computation in the constructor
    }

    // --- registration -----------------------------------------------------------------------------------------

    @Test
    void storesANormalisedEmailAndTheHashOfTheNfcPassword() {
        when(users.existsByEmail("piyush@example.com")).thenReturn(false);
        when(encoder.encode("\u00E9bcdefg1")).thenReturn("$2a$10$hash");
        when(users.saveAndFlush(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

        UserResponse response = service.register(
                new RegisterRequest("Piyush Dewangan", "  Piyush@Example.COM ", "e\u0301bcdefg1"));

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(users).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getEmail()).isEqualTo("piyush@example.com");
        assertThat(saved.getValue().getPasswordHash()).isEqualTo("$2a$10$hash");
        assertThat(saved.getValue().getRole()).isEqualTo(Role.USER);
        verify(encoder).encode("\u00E9bcdefg1");                    // NFC form, not the NFD input
        assertThat(response.email()).isEqualTo("piyush@example.com");
        assertThat(response.role()).isEqualTo(Role.USER);
    }

    @Test
    void anExistingEmailIsRejectedBeforeHashing() {
        when(users.existsByEmail("taken@example.com")).thenReturn(true);

        assertThatThrownBy(() -> service.register(new RegisterRequest("Taken", "TAKEN@example.com", "abcdefg1")))
                .isInstanceOf(EmailAlreadyExistsException.class);
        verify(encoder, never()).encode(any());
        verify(users, never()).saveAndFlush(any());
    }

    @Test
    void aConcurrentRegistrationOfTheSameEmailIsAConflict() {
        when(encoder.encode(any())).thenReturn("$2a$10$hash");
        when(users.saveAndFlush(any(User.class))).thenThrow(integrityViolation("uk_users_email", "23505"));

        assertThatThrownBy(() -> service.register(new RegisterRequest("Racer", "race@example.com", "abcdefg1")))
                .isInstanceOf(EmailAlreadyExistsException.class);
    }

    @Test
    void anyOtherIntegrityViolationIsRethrownUnchanged() {
        DataIntegrityViolationException other = integrityViolation("ck_users_role", "23514");
        when(encoder.encode(any())).thenReturn("$2a$10$hash");
        when(users.saveAndFlush(any(User.class))).thenThrow(other);

        assertThatThrownBy(() -> service.register(new RegisterRequest("Other", "other@example.com", "abcdefg1")))
                .isSameAs(other);
    }

    @Test
    void theRequestNeverPrintsThePassword() {
        RegisterRequest request = new RegisterRequest(" Piyush ", " p@example.com ", "Str0ngPass!");

        assertThat(request.toString()).doesNotContain("Str0ngPass!");
        assertThat(request.fullName()).isEqualTo("Piyush");
        assertThat(request.email()).isEqualTo("p@example.com");
        assertThat(request.password()).isEqualTo("Str0ngPass!");        // never trimmed or changed
    }

    // --- login ------------------------------------------------------------------------------------------------

    @Test
    void aSuccessfulLoginIssuesATokenForTheUserIdAndCurrentTokenVersion() {
        User user = user(true, 4);
        when(users.findByEmail("piyush@example.com")).thenReturn(Optional.of(user));
        when(encoder.matches("abcdefg1", USER_HASH)).thenReturn(true);
        when(jwtService.issueToken(USER_ID, 4)).thenReturn(new JwtService.IssuedToken("token-value", 3600, "jti-1"));

        LoginResponse response = service.login(new LoginRequest("  Piyush@Example.COM ", "abcdefg1"));

        assertThat(response.accessToken()).isEqualTo("token-value");
        assertThat(response.tokenType()).isEqualTo("Bearer");
        assertThat(response.expiresIn()).isEqualTo(3600);
        assertThat(response.user()).isEqualTo(
                new LoginResponse.UserSummary(USER_ID, "Piyush Dewangan", "piyush@example.com", Role.USER));
        assertThat(response.toString()).doesNotContain("token-value");
    }

    @Test
    void anUnknownEmailStillRunsOneBcryptComparisonAgainstTheDummyHash() {
        when(users.findByEmail("nobody@example.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.login(new LoginRequest("nobody@example.com", "abcdefg1")))
                .isInstanceOf(InvalidCredentialsException.class);
        verify(encoder).matches("abcdefg1", DUMMY_HASH);
        verifyNoInteractions(jwtService);
    }

    @Test
    void aWrongPasswordIsRejected() {
        User user = user(true, 0);
        when(users.findByEmail("piyush@example.com")).thenReturn(Optional.of(user));
        when(encoder.matches("wrongpass1", USER_HASH)).thenReturn(false);

        assertThatThrownBy(() -> service.login(new LoginRequest("piyush@example.com", "wrongpass1")))
                .isInstanceOf(InvalidCredentialsException.class);
        verifyNoInteractions(jwtService);
    }

    @Test
    void aDisabledAccountIsRejectedAfterTheSamePasswordCheck() {
        User disabled = user(false, 0);
        when(users.findByEmail("piyush@example.com")).thenReturn(Optional.of(disabled));
        when(encoder.matches("abcdefg1", USER_HASH)).thenReturn(true);

        assertThatThrownBy(() -> service.login(new LoginRequest("piyush@example.com", "abcdefg1")))
                .isInstanceOf(InvalidCredentialsException.class);
        verify(encoder).matches("abcdefg1", USER_HASH);     // same BCrypt work as for a wrong password
        verifyNoInteractions(jwtService);
    }

    @Test
    void unknownEmailWrongPasswordAndDisabledAccountFailIdentically() {
        User enabled = user(true, 0);
        User disabled = user(false, 0);
        when(users.findByEmail("nobody@example.com")).thenReturn(Optional.empty());
        when(users.findByEmail("wrong@example.com")).thenReturn(Optional.of(enabled));
        when(users.findByEmail("disabled@example.com")).thenReturn(Optional.of(disabled));
        when(encoder.matches("abcdefg1", USER_HASH)).thenReturn(true);
        when(encoder.matches("wrongpass1", USER_HASH)).thenReturn(false);

        List<InvalidCredentialsException> failures = List.of(
                loginFailure("nobody@example.com", "abcdefg1"),
                loginFailure("wrong@example.com", "wrongpass1"),
                loginFailure("disabled@example.com", "abcdefg1"));

        assertThat(failures).allSatisfy(e -> {
            assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_CREDENTIALS);
            assertThat(e.getMessage()).isEqualTo(ErrorCode.INVALID_CREDENTIALS.defaultDetail());
        });
    }

    @Test
    void aPasswordOver72BytesIsRejectedWithoutCallingBcryptOrTheDatabase() {
        String tooLong = "a1b" + "\u20AC".repeat(23) + "x";              // 73 bytes

        assertThatThrownBy(() -> service.login(new LoginRequest("piyush@example.com", tooLong)))
                .isInstanceOf(InvalidCredentialsException.class);
        verify(encoder, never()).matches(anyString(), anyString());
        verifyNoInteractions(users, jwtService);
    }

    @Test
    void aPasswordOfExactly72BytesReachesBcrypt() {
        String boundary = "a1b2" + "\uD83D\uDE00".repeat(17);             // 72 bytes
        User user = user(true, 0);
        when(users.findByEmail("piyush@example.com")).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> service.login(new LoginRequest("piyush@example.com", boundary)))
                .isInstanceOf(InvalidCredentialsException.class);
        verify(encoder).matches(boundary, USER_HASH);
    }

    @Test
    void anNfdPasswordIsComparedInItsNfcForm() {
        User user = user(true, 0);
        when(users.findByEmail("piyush@example.com")).thenReturn(Optional.of(user));
        when(encoder.matches("\u00E9bcdefg1", USER_HASH)).thenReturn(true);
        when(jwtService.issueToken(USER_ID, 0)).thenReturn(new JwtService.IssuedToken("t", 3600, "j"));

        service.login(new LoginRequest("piyush@example.com", "e\u0301bcdefg1"));

        verify(encoder).matches("\u00E9bcdefg1", USER_HASH);
    }

    @Test
    void theLoginRequestNeverPrintsThePassword() {
        assertThat(new LoginRequest("p@example.com", "Str0ngPass!").toString()).doesNotContain("Str0ngPass!");
    }

    // --- logout -----------------------------------------------------------------------------------------------

    @Test
    void logoutIncrementsTokenVersionAtomicallyWithCurrentTimestamp() {
        when(users.incrementTokenVersion(USER_ID, NOW)).thenReturn(1);

        service.logout(USER_ID);

        verify(users).incrementTokenVersion(USER_ID, NOW);
        verifyNoInteractions(encoder, jwtService);
    }

    @Test
    void logoutThrowsTokenRevokedWhenUserNoLongerExists() {
        when(users.incrementTokenVersion(USER_ID, NOW)).thenReturn(0);

        ApiException e = catchThrowableOfType(ApiException.class, () -> service.logout(USER_ID));

        assertThat(e.errorCode()).isEqualTo(ErrorCode.TOKEN_REVOKED);
        verifyNoInteractions(encoder, jwtService);
    }

    // --- helpers ----------------------------------------------------------------------------------------------

    private InvalidCredentialsException loginFailure(String email, String password) {
        return catchThrowableOfType(InvalidCredentialsException.class,
                () -> service.login(new LoginRequest(email, password)));
    }

    private static User user(boolean enabled, int tokenVersion) {
        User user = mock(User.class);
        when(user.getId()).thenReturn(USER_ID);
        when(user.getEmail()).thenReturn("piyush@example.com");
        when(user.getFullName()).thenReturn("Piyush Dewangan");
        when(user.getRole()).thenReturn(Role.USER);
        when(user.getPasswordHash()).thenReturn(USER_HASH);
        when(user.isEnabled()).thenReturn(enabled);
        when(user.getTokenVersion()).thenReturn(tokenVersion);
        return user;
    }

    private static DataIntegrityViolationException integrityViolation(String constraint, String sqlState) {
        return new DataIntegrityViolationException("violation",
                new ConstraintViolationException("violation", new SQLException("violation", sqlState), constraint));
    }
}
