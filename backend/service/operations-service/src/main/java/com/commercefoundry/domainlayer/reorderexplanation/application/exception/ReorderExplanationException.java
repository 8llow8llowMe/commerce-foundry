package com.commercefoundry.domainlayer.reorderexplanation.application.exception;

import lombok.Getter;

@Getter
public class ReorderExplanationException extends RuntimeException {

    private final ReorderExplanationErrorCode errorCode;

    public ReorderExplanationException(ReorderExplanationErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }
}
