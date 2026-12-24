package com.documind.auth;

import com.documind.common.exception.ErrorCode;
import org.springframework.security.core.AuthenticationException;

/**
 * A bearer token that can't be accepted. Carries the error code the client sees: {@code TOKEN_INVALID}
 * (malformed, bad signature, expired, wrong issuer, missing claims) or {@code TOKEN_REVOKED} (used by the JWT
 * filter in the next step when the user is missing, disabled or the token version no longer matches).
 *
 * <p>The message is for server logs only and never contains the token.
 */
public class TokenAuthenticationException extends AuthenticationException {

    private final ErrorCode errorCode;

    public TokenAuthenticationException(ErrorCode errorCode, String logMessage) {
        super(logMessage);
        this.errorCode = errorCode;
    }

    public TokenAuthenticationException(ErrorCode errorCode, String logMessage, Throwable cause) {
        super(logMessage, cause);
        this.errorCode = errorCode;
    }

    public ErrorCode errorCode() {
        return errorCode;
    }
}
