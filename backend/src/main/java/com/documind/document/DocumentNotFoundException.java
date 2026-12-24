package com.documind.document;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;

/** Thrown when a document does not exist or belongs to another user (404 avoids leaking existence). */
public class DocumentNotFoundException extends ApiException {

    public DocumentNotFoundException() {
        super(ErrorCode.NOT_FOUND, "Document not found");
    }
}
