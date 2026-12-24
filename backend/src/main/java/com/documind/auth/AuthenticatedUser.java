package com.documind.auth;

import com.documind.user.Role;
import java.security.Principal;
import java.util.UUID;

/**
 * The authenticated caller, as put into the {@code SecurityContext} by {@link JwtAuthenticationFilter}.
 * Controllers receive it with {@code @AuthenticationPrincipal AuthenticatedUser me}.
 *
 * <p>All values come from the database row checked on this request, not from the token. {@link #getName()} is
 * the user ID, so logs and Spring Security's {@code Authentication.getName()} never show the email.
 */
public record AuthenticatedUser(UUID id, String email, Role role) implements Principal {

    @Override
    public String getName() {
        return id.toString();
    }
}
