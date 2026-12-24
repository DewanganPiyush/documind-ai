package com.documind.chat;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;

/** Thrown when another request modified the same conversation while RAG execution was in flight. */
public class ConversationConflictException extends ApiException {

    public ConversationConflictException() {
        super(ErrorCode.CONVERSATION_CONFLICT);
    }
}
