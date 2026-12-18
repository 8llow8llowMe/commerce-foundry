package com.commercefoundry.domainlayer.product.application.exception;

import lombok.Getter;

@Getter
public class ProductPriceException extends RuntimeException {
    private final ProductPriceErrorCode errorCode;

    public ProductPriceException(ProductPriceErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    public ProductPriceException(ProductPriceErrorCode errorCode, Object... args) {
        super(errorCode.getMessage().formatted(args));
        this.errorCode = errorCode;
    }

    public ProductPriceException(ProductPriceErrorCode errorCode, Throwable cause) {
        super(errorCode.getMessage(), cause);
        this.errorCode = errorCode;
    }
}
