package com.documind.user;

import com.documind.auth.password.PasswordNormalizer;
import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;
import com.documind.common.exception.ValidationFailedException;
import com.documind.user.dto.ChangePasswordRequest;
import com.documind.user.dto.UserResponse;
import java.time.Clock;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The authenticated user's own account. Every method takes the ID of the authenticated caller only. */
@Service
public class UserService {

    private static final Logger log = LoggerFactory.getLogger(UserService.class);

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    public UserService(UserRepository users, PasswordEncoder passwordEncoder, Clock clock) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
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

    /**
     * Changes the authenticated user's password and revokes every existing token in one atomic SQL update.
     *
     * <ol>
     *   <li>NFC-normalise both passwords so NFC/NFD equivalents match.</li>
     *   <li>Reject identical new and current passwords with {@code 400 VALIDATION_FAILED} on {@code newPassword}.</li>
     *   <li>Reject a current password exceeding 72 UTF-8 bytes with {@code 422} without calling BCrypt.</li>
     *   <li>Load the user and verify the current password with BCrypt ({@code 422} if wrong).</li>
     *   <li>Hash the new password and update {@code password_hash}, {@code token_version} and {@code updated_at}
     *       in a single atomic {@code UPDATE} statement inside this transaction.</li>
     * </ol>
     */
    @Transactional
    public void changePassword(UUID authenticatedUserId, ChangePasswordRequest request) {
        String currentPassword = PasswordNormalizer.normalize(request.currentPassword());
        String newPassword = PasswordNormalizer.normalize(request.newPassword());

        if (newPassword.equals(currentPassword)) {
            throw new ValidationFailedException("newPassword",
                    "New password must be different from the current password");
        }
        if (PasswordNormalizer.utf8Length(currentPassword) > PasswordNormalizer.MAX_BCRYPT_BYTES) {
            throw new CurrentPasswordIncorrectException();
        }

        User user = users.findById(authenticatedUserId)
                .orElseThrow(() -> new ApiException(ErrorCode.TOKEN_REVOKED));
        if (!passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
            throw new CurrentPasswordIncorrectException();
        }

        String newHash = passwordEncoder.encode(newPassword);
        int updated = users.updatePasswordAndIncrementTokenVersion(authenticatedUserId, newHash, clock.instant());
        if (updated == 0) {
            throw new ApiException(ErrorCode.TOKEN_REVOKED);
        }
        log.info("User {} changed password", authenticatedUserId);
    }
}
