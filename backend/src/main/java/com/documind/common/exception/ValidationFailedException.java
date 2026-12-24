package com.documind.common.exception;

import java.util.List;

/**
 * A validation rule checked in a service rather than with Bean Validation (for example "the new password must
 * differ from the current one"). Produces exactly the same {@code 400 VALIDATION_FAILED} shape as a failed
 * {@code @Valid} request body.
 */
public class ValidationFailedException extends ApiException {

    private final transient List<InvalidField> fieldErrors;

    public ValidationFailedException(String field, String message) {
        super(ErrorCode.VALIDATION_FAILED);
        this.fieldErrors = List.of(new InvalidField(field, message));
    }

    @Override
    public List<InvalidField> fieldErrors() {
        return fieldErrors;
    }
}
