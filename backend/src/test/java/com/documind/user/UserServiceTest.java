package com.documind.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;
import com.documind.common.exception.InvalidField;
import com.documind.common.exception.ValidationFailedException;
import com.documind.user.dto.ChangePasswordRequest;
import com.documind.user.dto.UserResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

class UserServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-24T04:15:00Z");
    private static final String OLD_HASH = "$2a$10$oldhash";
    private static final String NEW_HASH = "$2a$10$newhash";

    private final UserRepository users = mock(UserRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final UserService service = new UserService(users, encoder, clock);

    // --- getCurrentUser ---------------------------------------------------------------------------------------

    @Test
    void returnsThePublicViewOfTheAuthenticatedUser() {
        UUID id = UUID.randomUUID();
        User user = User.newUser("me@example.com", "$2a$10$hash", "Me", Role.USER);
        when(users.findById(id)).thenReturn(Optional.of(user));

        UserResponse response = service.getCurrentUser(id);

        assertThat(response.email()).isEqualTo("me@example.com");
        assertThat(response.toString()).doesNotContain("$2a$10$hash");
    }

    @Test
    void anAccountDeletedAfterTheTokenCheckIsTokenRevoked() {
        UUID id = UUID.randomUUID();
        when(users.findById(id)).thenReturn(Optional.empty());

        ApiException e = catchThrowableOfType(ApiException.class, () -> service.getCurrentUser(id));

        assertThat(e.errorCode()).isEqualTo(ErrorCode.TOKEN_REVOKED);
    }

    // --- changePassword ---------------------------------------------------------------------------------------

    @Test
    void changesPasswordAndIncrementsTokenVersionAtomicallyUsingNfcForms() {
        UUID id = UUID.randomUUID();
        User user = User.newUser("me@example.com", OLD_HASH, "Me", Role.USER);
        when(users.findById(id)).thenReturn(Optional.of(user));
        when(encoder.matches("\u00E9bcdefg1", OLD_HASH)).thenReturn(true);
        when(encoder.encode("\u00E9bcdefg2")).thenReturn(NEW_HASH);
        when(users.updatePasswordAndIncrementTokenVersion(id, NEW_HASH, NOW)).thenReturn(1);

        service.changePassword(id, new ChangePasswordRequest("e\u0301bcdefg1", "e\u0301bcdefg2"));

        verify(encoder).matches("\u00E9bcdefg1", OLD_HASH);
        verify(encoder).encode("\u00E9bcdefg2");
        verify(users).updatePasswordAndIncrementTokenVersion(id, NEW_HASH, NOW);
        verify(users, never()).save(any());
        verify(users, never()).saveAndFlush(any());
        verify(users, never()).incrementTokenVersion(any(), any());
    }

    @Test
    void identicalNewAndCurrentPasswordIsRejectedWithoutTouchingDatabaseOrEncoder() {
        UUID id = UUID.randomUUID();

        ValidationFailedException e = catchThrowableOfType(ValidationFailedException.class,
                () -> service.changePassword(id, new ChangePasswordRequest("Str0ngPass!", "Str0ngPass!")));

        assertThat(e.errorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
        assertThat(e.fieldErrors()).extracting(InvalidField::field).containsExactly("newPassword");
        verifyNoInteractions(users, encoder);
    }

    @Test
    void nfcAndNfdEquivalentPasswordsAreRejectedAsIdenticalInBothDirections() {
        UUID id = UUID.randomUUID();
        String nfc = "\u00E9bcdefg1";
        String nfd = "e\u0301bcdefg1";

        ValidationFailedException first = catchThrowableOfType(ValidationFailedException.class,
                () -> service.changePassword(id, new ChangePasswordRequest(nfc, nfd)));
        ValidationFailedException second = catchThrowableOfType(ValidationFailedException.class,
                () -> service.changePassword(id, new ChangePasswordRequest(nfd, nfc)));

        assertThat(first.errorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
        assertThat(first.fieldErrors()).extracting(InvalidField::field).containsExactly("newPassword");
        assertThat(second.errorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
        assertThat(second.fieldErrors()).extracting(InvalidField::field).containsExactly("newPassword");
        verifyNoInteractions(users, encoder);
    }

    @Test
    void aCurrentPasswordOver72BytesIsRejectedWithoutCallingBcryptOrDatabase() {
        UUID id = UUID.randomUUID();
        String tooLong = "a1b" + "\u20AC".repeat(23) + "x";              // 73 UTF-8 bytes

        CurrentPasswordIncorrectException e = catchThrowableOfType(CurrentPasswordIncorrectException.class,
                () -> service.changePassword(id, new ChangePasswordRequest(tooLong, "NewPass123!")));

        assertThat(e.errorCode()).isEqualTo(ErrorCode.CURRENT_PASSWORD_INCORRECT);
        verifyNoInteractions(users, encoder);
    }

    @Test
    void aCurrentPasswordOfExactly72BytesReachesBcrypt() {
        UUID id = UUID.randomUUID();
        String boundary = "a1b2" + "\uD83D\uDE00".repeat(17);             // 72 UTF-8 bytes
        User user = User.newUser("me@example.com", OLD_HASH, "Me", Role.USER);
        when(users.findById(id)).thenReturn(Optional.of(user));
        when(encoder.matches(boundary, OLD_HASH)).thenReturn(false);

        CurrentPasswordIncorrectException e = catchThrowableOfType(CurrentPasswordIncorrectException.class,
                () -> service.changePassword(id, new ChangePasswordRequest(boundary, "NewPass123!")));

        assertThat(e.errorCode()).isEqualTo(ErrorCode.CURRENT_PASSWORD_INCORRECT);
        verify(encoder).matches(boundary, OLD_HASH);
        verify(encoder, never()).encode(any());
        verify(users, never()).updatePasswordAndIncrementTokenVersion(any(), any(), any());
    }

    @Test
    void anIncorrectCurrentPasswordNeverEncodesOrUpdates() {
        UUID id = UUID.randomUUID();
        User user = User.newUser("me@example.com", OLD_HASH, "Me", Role.USER);
        when(users.findById(id)).thenReturn(Optional.of(user));
        when(encoder.matches("Wr0ngPass!", OLD_HASH)).thenReturn(false);

        CurrentPasswordIncorrectException e = catchThrowableOfType(CurrentPasswordIncorrectException.class,
                () -> service.changePassword(id, new ChangePasswordRequest("Wr0ngPass!", "NewPass123!")));

        assertThat(e.errorCode()).isEqualTo(ErrorCode.CURRENT_PASSWORD_INCORRECT);
        verify(encoder, never()).encode(any());
        verify(users, never()).updatePasswordAndIncrementTokenVersion(any(), any(), any());
    }

    @Test
    void missingAccountDuringLoadOrUpdateThrowsTokenRevoked() {
        UUID missingId = UUID.randomUUID();
        when(users.findById(missingId)).thenReturn(Optional.empty());

        ApiException onLoad = catchThrowableOfType(ApiException.class,
                () -> service.changePassword(missingId, new ChangePasswordRequest("Str0ngPass!", "NewPass123!")));
        assertThat(onLoad.errorCode()).isEqualTo(ErrorCode.TOKEN_REVOKED);

        UUID deletedBetween = UUID.randomUUID();
        User user = User.newUser("me@example.com", OLD_HASH, "Me", Role.USER);
        when(users.findById(deletedBetween)).thenReturn(Optional.of(user));
        when(encoder.matches("Str0ngPass!", OLD_HASH)).thenReturn(true);
        when(encoder.encode("NewPass123!")).thenReturn(NEW_HASH);
        when(users.updatePasswordAndIncrementTokenVersion(deletedBetween, NEW_HASH, NOW)).thenReturn(0);

        ApiException onUpdate = catchThrowableOfType(ApiException.class,
                () -> service.changePassword(deletedBetween, new ChangePasswordRequest("Str0ngPass!", "NewPass123!")));
        assertThat(onUpdate.errorCode()).isEqualTo(ErrorCode.TOKEN_REVOKED);
    }

    @Test
    void theChangePasswordRequestNeverPrintsEitherPassword() {
        ChangePasswordRequest request = new ChangePasswordRequest("OldPass1!", "NewPass2!");

        assertThat(request.toString()).doesNotContain("OldPass1!", "NewPass2!");
    }
}
