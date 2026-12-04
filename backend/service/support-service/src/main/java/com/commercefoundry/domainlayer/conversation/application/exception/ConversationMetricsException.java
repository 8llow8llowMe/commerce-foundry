package com.commercefoundry.domainlayer.conversation.application.exception;

import lombok.Getter;

@Getter
public class ConversationMetricsException extends RuntimeException {
    private final ConversationMetricsErrorCode errorCode;

    public ConversationMetricsException(ConversationMetricsErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }
}
