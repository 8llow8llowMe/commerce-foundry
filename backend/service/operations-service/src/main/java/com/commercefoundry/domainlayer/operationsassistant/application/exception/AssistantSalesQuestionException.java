package com.commercefoundry.domainlayer.operationsassistant.application.exception;

import lombok.Getter;

@Getter
public class AssistantSalesQuestionException extends RuntimeException {

    private final AssistantSalesQuestionErrorCode errorCode;

    public AssistantSalesQuestionException(AssistantSalesQuestionErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }
}
