package com.documind.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;
import com.documind.user.dto.UserResponse;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class UserServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final UserService service = new UserService(users);

    @Test
    void returnsThePublicViewOfTheAuthenticatedUser() {
        UUID id = UUID.randomUUID();
        User user = User.newUser("me@example.com", "$2a$10$hash", "Me", Role.USER);
        when(users.findById(id)).thenReturn(Optional.of(user));

        UserResponse response = service.getCurrentUser(id);

        assertThat(response.email()).isEqualTo("me@example.com");
        assertThat(response.toString()).doesNotContain("$2a$10$hash");
    }

    @Test
    void anAccountDeletedAfterTheTokenCheckIsTokenRevoked() {
        UUID id = UUID.randomUUID();
        when(users.findById(id)).thenReturn(Optional.empty());

        ApiException e = catchThrowableOfType(ApiException.class, () -> service.getCurrentUser(id));

        assertThat(e.errorCode()).isEqualTo(ErrorCode.TOKEN_REVOKED);
    }
}
