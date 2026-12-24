package com.documind.auth;

import com.documind.auth.dto.RegisterRequest;
import com.documind.user.dto.UserResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Public authentication endpoints (docs/api-documentation.md §6.2). Only HTTP concerns; logic in the service. */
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
}
