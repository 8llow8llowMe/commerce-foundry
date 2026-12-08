package com.commercefoundry.domainlayer.outboxobservation.application.exception;

import lombok.Getter;

@Getter
public class OutboxObservationException extends RuntimeException {

    private final OutboxObservationErrorCode errorCode;

    public OutboxObservationException(OutboxObservationErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }
}
