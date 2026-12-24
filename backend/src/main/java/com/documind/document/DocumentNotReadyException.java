package com.documind.document;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;

/** Thrown when a user tries to create or continue a conversation on a document that is not yet COMPLETED. */
public class DocumentNotReadyException extends ApiException {

    public DocumentNotReadyException() {
        super(ErrorCode.DOCUMENT_NOT_READY);
    }

    public DocumentNotReadyException(String detail) {
        super(ErrorCode.DOCUMENT_NOT_READY, detail);
    }
}
