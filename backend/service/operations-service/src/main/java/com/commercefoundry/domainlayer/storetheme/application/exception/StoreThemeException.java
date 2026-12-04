package com.commercefoundry.domainlayer.storetheme.application.exception;

import lombok.Getter;

@Getter
public class StoreThemeException extends RuntimeException {
    private final StoreThemeErrorCode errorCode;

    public StoreThemeException(StoreThemeErrorCode errorCode) {
        this(errorCode, null);
    }

    public StoreThemeException(StoreThemeErrorCode errorCode, Throwable cause) {
        super(errorCode.getMessage(), cause);
        this.errorCode = errorCode;
    }
}
