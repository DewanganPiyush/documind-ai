package com.documind.document;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;

/** Thrown when an upload failed and the database row is confirmed absent (safe to retry). */
public class UploadFailedException extends ApiException {

    public UploadFailedException() {
        super(ErrorCode.UPLOAD_FAILED);
    }
}
