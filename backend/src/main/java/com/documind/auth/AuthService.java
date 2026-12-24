package com.documind.auth;

import com.documind.auth.dto.LoginRequest;
import com.documind.auth.dto.LoginResponse;
import com.documind.auth.dto.RegisterRequest;
import com.documind.auth.password.PasswordNormalizer;
import com.documind.common.persistence.DatabaseConstraints;
import com.documind.user.EmailNormalizer;
import com.documind.user.Role;
import com.documind.user.User;
import com.documind.user.UserRepository;
import com.documind.user.dto.UserResponse;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Registration and login (logout follows in a later step). */
@Service
public class AuthService {

    static final String EMAIL_CONSTRAINT = "uk_users_email";

    /** BCrypt only processes the first 72 bytes; Spring's encoder throws for longer input. */
    static final int MAX_BCRYPT_BYTES = 72;

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    /**
     * Hash of a random value nobody knows, compared against when the email doesn't exist, so a login for an
     * unknown email costs the same BCrypt time as one for a real account (no account discovery by timing).
     */
    private final String dummyPasswordHash;

    public AuthService(UserRepository users, PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.dummyPasswordHash = passwordEncoder.encode("dummy-" + UUID.randomUUID());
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

    /**
     * Checks the credentials and issues an access token.
     *
     * <ol>
     *   <li>Normalise the email and NFC-normalise the password (same forms as at registration).</li>
     *   <li>Password over 72 bytes → {@code 401} without calling BCrypt: it can't be a valid password, and the
     *       encoder would throw.</li>
     *   <li>Unknown email → one BCrypt comparison against a dummy hash, then {@code 401}.</li>
     *   <li>Known email → BCrypt comparison. Wrong password <b>or disabled account</b> → the same {@code 401}.
     *       The password is checked before the account state, so a disabled account costs the same time and gives
     *       the same answer as a wrong password.</li>
     *   <li>Success → a token carrying the user ID and current token version.</li>
     * </ol>
     */
    @Transactional(readOnly = true)
    public LoginResponse login(LoginRequest request) {
        String email = EmailNormalizer.normalize(request.email());
        String password = PasswordNormalizer.normalize(request.password());
        if (PasswordNormalizer.utf8Length(password) > MAX_BCRYPT_BYTES) {
            throw new InvalidCredentialsException();
        }

        Optional<User> found = users.findByEmail(email);
        if (found.isEmpty()) {
            passwordEncoder.matches(password, dummyPasswordHash);     // result ignored: equal timing only
            throw new InvalidCredentialsException();
        }
        User user = found.get();
        boolean passwordMatches = passwordEncoder.matches(password, user.getPasswordHash());
        if (!passwordMatches || !user.isEnabled()) {
            throw new InvalidCredentialsException();
        }

        JwtService.IssuedToken token = jwtService.issueToken(user.getId(), user.getTokenVersion());
        log.info("User {} logged in (jti {})", user.getId(), token.tokenId());
        return new LoginResponse(token.value(), LoginResponse.BEARER, token.expiresInSeconds(),
                LoginResponse.UserSummary.from(user));
    }
}
