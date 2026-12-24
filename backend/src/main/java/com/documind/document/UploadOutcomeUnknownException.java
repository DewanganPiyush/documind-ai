package com.documind.document;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;

/** Thrown when a commit-phase failure prevented confirming whether the document row was persisted. */
public class UploadOutcomeUnknownException extends ApiException {

    public UploadOutcomeUnknownException() {
        super(ErrorCode.UPLOAD_OUTCOME_UNKNOWN);
    }
}
