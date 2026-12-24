package com.documind.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code POST /api/v1/auth/login}. Only presence is validated here: a password that breaks the
 * registration rules can't be correct anyway, and the answer for every wrong credential is the same generic
 * {@code 401 INVALID_CREDENTIALS}.
 */
public record LoginRequest(
        @NotBlank @Size(max = 255) String email,
        @NotBlank String password) {

    public LoginRequest {
        email = email == null ? null : email.strip();
    }

    /** Never print the password (the default record {@code toString} would). */
    @Override
    public String toString() {
        return "LoginRequest[email=" + email + ", password=***]";
    }
}
