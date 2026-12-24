package com.documind.auth.dto;

import com.documind.user.Role;
import com.documind.user.User;
import java.util.UUID;

/**
 * Response of a successful login (docs/api-documentation.md §6.3):
 * {@code { accessToken, tokenType: "Bearer", expiresIn, user: { id, fullName, email, role } }}.
 */
public record LoginResponse(String accessToken, String tokenType, long expiresIn, UserSummary user) {

    public static final String BEARER = "Bearer";

    /** Never print the token (the default record {@code toString} would). */
    @Override
    public String toString() {
        return "LoginResponse[accessToken=***, tokenType=" + tokenType + ", expiresIn=" + expiresIn
                + ", user=" + user + "]";
    }

    /** The logged-in user as shown in the response; no password hash, no token version. */
    public record UserSummary(UUID id, String fullName, String email, Role role) {

        public static UserSummary from(User user) {
            return new UserSummary(user.getId(), user.getFullName(), user.getEmail(), user.getRole());
        }
    }
}
