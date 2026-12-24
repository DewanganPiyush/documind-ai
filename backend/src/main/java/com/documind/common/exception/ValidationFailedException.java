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

    public ValidationFailedException(List<InvalidField> fieldErrors) {
        super(ErrorCode.VALIDATION_FAILED);
        if (fieldErrors == null || fieldErrors.isEmpty()) {
            throw new IllegalArgumentException("fieldErrors must not be empty");
        }
        this.fieldErrors = List.copyOf(fieldErrors);
    }

    @Override
    public List<InvalidField> fieldErrors() {
        return fieldErrors;
    }
}
