package com.documind.common.exception;

import java.util.List;

/**
 * Base class for expected business errors (duplicate email, wrong current password, ...).
 * {@link GlobalExceptionHandler} turns it into a {@code ProblemDetail} with the code's HTTP status.
 *
 * <p>The exception message is the {@code detail} shown to the client, so it must be user-safe:
 * never put submitted values, SQL or other internals into it.
 */
public class ApiException extends RuntimeException {

    private final ErrorCode errorCode;

    public ApiException(ErrorCode errorCode) {
        this(errorCode, errorCode.defaultDetail());
    }

    public ApiException(ErrorCode errorCode, String detail) {
        super(detail);
        this.errorCode = errorCode;
    }

    public ErrorCode errorCode() {
        return errorCode;
    }

    /** Field-level errors to include in the response; empty for most exceptions. */
    public List<InvalidField> fieldErrors() {
        return List.of();
    }
}
