package com.commercefoundry.domainlayer.operationsassistant.application.exception;

import lombok.Getter;

@Getter
public class AssistantSalesQuestionException extends RuntimeException {

    private final AssistantSalesQuestionErrorCode errorCode;

    public AssistantSalesQuestionException(AssistantSalesQuestionErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    /** 메시지의 {@code %s} 를 채운다. */
    public AssistantSalesQuestionException(AssistantSalesQuestionErrorCode errorCode, Object... args) {
        super(errorCode.getMessage().formatted(args));
        this.errorCode = errorCode;
    }

    /** 원인은 진단용으로만 남긴다. 응답은 오류 코드의 고정 문구만 쓴다. */
    public AssistantSalesQuestionException(AssistantSalesQuestionErrorCode errorCode, Throwable cause) {
        super(errorCode.getMessage(), cause);
        this.errorCode = errorCode;
    }
}
