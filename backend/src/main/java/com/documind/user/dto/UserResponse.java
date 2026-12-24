package com.documind.user.dto;

import com.documind.user.Role;
import com.documind.user.User;
import java.time.Instant;
import java.util.UUID;

/**
 * Public view of an account (registration response, later {@code GET /users/me}).
 * Never contains the password hash or the token version.
 */
public record UserResponse(UUID id, String fullName, String email, Role role, Instant createdAt) {

    public static UserResponse from(User user) {
        return new UserResponse(user.getId(), user.getFullName(), user.getEmail(), user.getRole(),
                user.getCreatedAt());
    }
}
