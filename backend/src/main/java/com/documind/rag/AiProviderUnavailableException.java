package com.documind.rag;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;

/** Thrown when the AI provider is unreachable or rejects/fails a query embedding or chat completion request. */
public class AiProviderUnavailableException extends ApiException {

    public AiProviderUnavailableException() {
        super(ErrorCode.AI_PROVIDER_UNAVAILABLE);
    }

    public AiProviderUnavailableException(Throwable cause) {
        super(ErrorCode.AI_PROVIDER_UNAVAILABLE);
        initCause(cause);
    }
}
