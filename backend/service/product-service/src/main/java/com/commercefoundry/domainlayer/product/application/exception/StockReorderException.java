package com.commercefoundry.domainlayer.product.application.exception;

import lombok.Getter;

@Getter
public class StockReorderException extends RuntimeException {

    private final StockReorderErrorCode errorCode;

    public StockReorderException(StockReorderErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    public StockReorderException(StockReorderErrorCode errorCode, Throwable cause) {
        super(errorCode.getMessage(), cause);
        this.errorCode = errorCode;
    }
}
