package com.commercefoundry.domainlayer.customercareguide.application.exception;

import lombok.Getter;

@Getter
public class CustomerCareGuideException extends RuntimeException {
    private final CustomerCareGuideErrorCode errorCode;

    public CustomerCareGuideException(CustomerCareGuideErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    public CustomerCareGuideException(CustomerCareGuideErrorCode errorCode, Throwable cause) {
        super(errorCode.getMessage(), cause);
        this.errorCode = errorCode;
    }
}
