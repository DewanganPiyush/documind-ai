package com.documind.document;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;

/** Thrown when an operation (such as reprocessing) is not allowed in the document's current status. */
public class InvalidDocumentStateException extends ApiException {

    public InvalidDocumentStateException(String detail) {
        super(ErrorCode.INVALID_DOCUMENT_STATE, detail);
    }
}
