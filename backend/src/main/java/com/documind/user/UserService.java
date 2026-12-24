package com.documind.user;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;
import com.documind.user.dto.UserResponse;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The authenticated user's own account. Every method takes the ID of the authenticated caller only. */
@Service
public class UserService {

    private final UserRepository users;

    public UserService(UserRepository users) {
        this.users = users;
    }

    /**
     * @param authenticatedUserId the ID from the security context, never from the request
     * @throws ApiException {@code 401 TOKEN_REVOKED} if the account was deleted after the token was checked
     */
    @Transactional(readOnly = true)
    public UserResponse getCurrentUser(UUID authenticatedUserId) {
        return users.findById(authenticatedUserId)
                .map(UserResponse::from)
                .orElseThrow(() -> new ApiException(ErrorCode.TOKEN_REVOKED));
    }
}
