package com.documind.chat;

import com.documind.common.exception.ApiException;
import com.documind.common.exception.ErrorCode;

/** Thrown when a conversation does not exist or belongs to another user (404 avoids leaking existence). */
public class ConversationNotFoundException extends ApiException {

    public ConversationNotFoundException() {
        super(ErrorCode.NOT_FOUND, "Conversation not found");
    }
}
