package com.documind.user;

import com.documind.auth.AuthenticatedUser;
import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;
import com.documind.user.dto.ChangePasswordRequest;
import com.documind.user.dto.UserResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The caller's own account (docs/api-documentation.md §6.2). There is deliberately no {@code /users/{id}}
 * endpoint: the user is always the authenticated one, so no request can name another user's ID.
 */
@RestController
@RequestMapping("/api/v1/users")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    /** {@code 200} with the profile; {@code 401} without a valid token. */
    @GetMapping("/me")
    public UserResponse me(@AuthenticationPrincipal AuthenticatedUser me) {
        if (me == null) {
            // Only possible if something other than the JWT filter authenticated the request
            throw new ApiException(ErrorCode.AUTHENTICATION_REQUIRED);
        }
        return userService.getCurrentUser(me.id());
    }

    /**
     * {@code 204} after atomically updating {@code password_hash} and incrementing {@code token_version};
     * {@code 400 VALIDATION_FAILED}; {@code 401}; {@code 422 CURRENT_PASSWORD_INCORRECT}.
     */
    @PutMapping("/me/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePassword(@AuthenticationPrincipal AuthenticatedUser me,
            @Valid @RequestBody ChangePasswordRequest request) {
        if (me == null) {
            throw new ApiException(ErrorCode.AUTHENTICATION_REQUIRED);
        }
        userService.changePassword(me.id(), request);
    }
}
