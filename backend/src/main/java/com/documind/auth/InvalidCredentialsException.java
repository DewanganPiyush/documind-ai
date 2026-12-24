package com.documind.auth;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;

/**
 * {@code 401 INVALID_CREDENTIALS}. Deliberately used for every login failure (unknown email, wrong password,
 * disabled account, over-long password), always with the same message, so the response never reveals which
 * accounts exist or are disabled.
 */
public class InvalidCredentialsException extends ApiException {

    public InvalidCredentialsException() {
        super(ErrorCode.INVALID_CREDENTIALS);
    }
}
