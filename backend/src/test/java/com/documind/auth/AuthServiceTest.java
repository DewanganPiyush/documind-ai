package com.documind.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.documind.auth.dto.RegisterRequest;
import com.documind.user.Role;
import com.documind.user.User;
import com.documind.user.UserRepository;
import com.documind.user.dto.UserResponse;
import java.sql.SQLException;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;

/** Registration rules without Spring or a database. */
class AuthServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final AuthService service = new AuthService(users, encoder);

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

    private static DataIntegrityViolationException integrityViolation(String constraint, String sqlState) {
        return new DataIntegrityViolationException("violation",
                new ConstraintViolationException("violation", new SQLException("violation", sqlState), constraint));
    }
}
