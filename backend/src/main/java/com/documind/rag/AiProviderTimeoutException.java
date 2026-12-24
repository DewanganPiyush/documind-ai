package com.documind.rag;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;

/** Thrown when the AI provider times out during query embedding or chat completion. */
public class AiProviderTimeoutException extends ApiException {

    public AiProviderTimeoutException() {
        super(ErrorCode.AI_PROVIDER_TIMEOUT);
    }

    public AiProviderTimeoutException(Throwable cause) {
        super(ErrorCode.AI_PROVIDER_TIMEOUT);
        initCause(cause);
    }
}
