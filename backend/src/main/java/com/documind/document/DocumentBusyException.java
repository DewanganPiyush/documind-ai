package com.documind.document;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;

/** Thrown when a user attempts to delete a document that is currently in {@link DocumentStatus#PROCESSING}. */
public class DocumentBusyException extends ApiException {

    public DocumentBusyException() {
        super(ErrorCode.DOCUMENT_BUSY);
    }
}
