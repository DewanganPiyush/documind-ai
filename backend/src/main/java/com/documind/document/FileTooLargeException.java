package com.documind.document;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;

/** Thrown when an uploaded PDF exceeds the configured maximum file size (413 {@code FILE_TOO_LARGE}). */
public class FileTooLargeException extends ApiException {

    public FileTooLargeException() {
        super(ErrorCode.FILE_TOO_LARGE);
    }
}
