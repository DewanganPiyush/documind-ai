package com.documind.auth;

import com.documind.auth.dto.LoginRequest;
import com.documind.auth.dto.LoginResponse;
import com.documind.auth.dto.RegisterRequest;
import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;
import com.documind.user.dto.UserResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Authentication endpoints (docs/api-documentation.md §6.2). Only HTTP concerns; logic in the service. */
@RestController
@RequestMapping(AuthEndpoints.BASE_PATH)
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    /** {@code 201} with the new account; {@code 400 VALIDATION_FAILED}; {@code 409 EMAIL_ALREADY_EXISTS}. */
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public UserResponse register(@Valid @RequestBody RegisterRequest request) {
        return authService.register(request);
    }

    /**
     * {@code 200} with an access token; {@code 400 VALIDATION_FAILED} for missing fields;
     * {@code 401 INVALID_CREDENTIALS} for every wrong credential (one generic answer, no account discovery).
     */
    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request);
    }

    /** {@code 204} after incrementing {@code token_version}; {@code 401} without a valid token. */
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@AuthenticationPrincipal AuthenticatedUser me) {
        if (me == null) {
            throw new ApiException(ErrorCode.AUTHENTICATION_REQUIRED);
        }
        authService.logout(me.id());
    }
}
