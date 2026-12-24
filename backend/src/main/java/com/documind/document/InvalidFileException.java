package com.documind.document;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;

/** Thrown when an uploaded file fails type, magic-byte, filename, or emptiness validation. */
public class InvalidFileException extends ApiException {

    public InvalidFileException(String detail) {
        super(ErrorCode.INVALID_FILE, detail);
    }
}
