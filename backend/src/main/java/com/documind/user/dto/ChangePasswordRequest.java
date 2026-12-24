package com.documind.user.dto;

import com.documind.auth.password.BcryptSafePassword;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * Body of {@code PUT /api/v1/users/me/password} (docs/api-documentation.md §6.2, §6.3).
 *
 * <p>Neither password is stripped of whitespace: passwords are used exactly as typed (only NFC-normalised in
 * the service). {@link #toString()} masks both values so they never leak into logs.
 */
public record ChangePasswordRequest(
        @NotBlank String currentPassword,
        @NotNull @BcryptSafePassword String newPassword) {

    @Override
    public String toString() {
        return "ChangePasswordRequest[currentPassword=***, newPassword=***]";
    }
}
