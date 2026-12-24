package com.documind.user;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;

/**
 * {@code 422 CURRENT_PASSWORD_INCORRECT}: the authenticated user supplied the wrong current password when
 * attempting to change it. Uses 422 rather than 401 so clients do not treat a typo as an expired session.
 */
public class CurrentPasswordIncorrectException extends ApiException {

    public CurrentPasswordIncorrectException() {
        super(ErrorCode.CURRENT_PASSWORD_INCORRECT);
    }
}
