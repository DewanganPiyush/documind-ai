package com.documind.auth.dto;

import com.documind.auth.password.BcryptSafePassword;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code POST /api/v1/auth/register}.
 *
 * <p>There is deliberately no {@code role} field: whatever a client sends, a new account is always a
 * {@code USER} (no mass assignment). {@code fullName} and {@code email} are stripped of surrounding whitespace
 * before validation; the password is used exactly as typed (only NFC-normalised later).
 */
public record RegisterRequest(
        @NotBlank @Size(min = 2, max = 100) String fullName,
        @NotBlank @Email @Size(max = 255) String email,
        @NotNull @BcryptSafePassword String password) {

    public RegisterRequest {
        fullName = fullName == null ? null : fullName.strip();
        email = email == null ? null : email.strip();
    }

    /** Never print the password (the default record {@code toString} would). */
    @Override
    public String toString() {
        return "RegisterRequest[fullName=" + fullName + ", email=" + email + ", password=***]";
    }
}
