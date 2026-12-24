package com.documind.user;

import java.util.UUID;

/**
 * The five columns the JWT filter needs on every request (docs/architecture.md §2.5.1): one primary-key lookup,
 * without loading the password hash.
 */
public record AuthUserView(UUID id, String email, Role role, boolean enabled, int tokenVersion) {
}
