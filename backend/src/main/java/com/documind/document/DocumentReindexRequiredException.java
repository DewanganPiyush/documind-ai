package com.documind.document;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;

/** Thrown when a document was embedded with a non-active embedding profile and must be reprocessed first. */
public class DocumentReindexRequiredException extends ApiException {

    public DocumentReindexRequiredException() {
        super(ErrorCode.DOCUMENT_REINDEX_REQUIRED);
    }
}
