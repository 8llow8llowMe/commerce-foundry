package com.commercefoundry.domainlayer.product.application.exception;

import lombok.Getter;

@Getter
public class RestockAlertException extends RuntimeException {

    private final RestockAlertErrorCode errorCode;

    public RestockAlertException(RestockAlertErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }
}
