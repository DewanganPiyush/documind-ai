package com.documind.auth;

import com.documind.auth.dto.RegisterRequest;
import com.documind.auth.password.PasswordNormalizer;
import com.documind.common.persistence.DatabaseConstraints;
import com.documind.user.EmailNormalizer;
import com.documind.user.Role;
import com.documind.user.User;
import com.documind.user.UserRepository;
import com.documind.user.dto.UserResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Registration (login and logout follow in the next steps). */
@Service
public class AuthService {

    static final String EMAIL_CONSTRAINT = "uk_users_email";

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;

    public AuthService(UserRepository users, PasswordEncoder passwordEncoder) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
    }

    /**
     * Creates a new {@code USER} account.
     *
     * <ol>
     *   <li>Normalise the email; if it is already registered → {@code 409 EMAIL_ALREADY_EXISTS}.</li>
     *   <li>NFC-normalise the password and hash it with BCrypt.</li>
     *   <li>Insert and flush immediately, so a unique-constraint violation happens here, inside this method.
     *       That covers two simultaneous registrations with the same email, which both pass step 1.</li>
     * </ol>
     *
     * <p>Only a violation of {@code uk_users_email} means "email taken". Any other integrity error is a real
     * problem and is re-thrown unchanged (→ {@code 500}). Either way the exception leaves this method, so the
     * transaction is rolled back cleanly.
     */
    @Transactional
    public UserResponse register(RegisterRequest request) {
        String email = EmailNormalizer.normalize(request.email());
        if (users.existsByEmail(email)) {
            throw new EmailAlreadyExistsException();
        }
        String passwordHash = passwordEncoder.encode(PasswordNormalizer.normalize(request.password()));
        User user = User.newUser(email, passwordHash, request.fullName(), Role.USER);
        try {
            user = users.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            if (DatabaseConstraints.isViolationOf(e, EMAIL_CONSTRAINT)) {
                throw new EmailAlreadyExistsException();
            }
            throw e;
        }
        log.info("Registered user {}", user.getId());
        return UserResponse.from(user);
    }
}
