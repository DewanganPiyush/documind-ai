package com.documind.auth;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;

/** {@code 409 EMAIL_ALREADY_EXISTS}: an account with this (normalised) email is already registered. */
public class EmailAlreadyExistsException extends ApiException {

    public EmailAlreadyExistsException() {
        super(ErrorCode.EMAIL_ALREADY_EXISTS);
    }
}
