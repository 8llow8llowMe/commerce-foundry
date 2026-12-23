package com.commercefoundry.domainlayer.product.application.exception;

import lombok.Getter;

@Getter
public class ProductDetailImageException extends RuntimeException {

    private final ProductDetailImageErrorCode errorCode;

    public ProductDetailImageException(ProductDetailImageErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    public ProductDetailImageException(ProductDetailImageErrorCode errorCode, Object... args) {
        super(errorCode.getMessage().formatted(args));
        this.errorCode = errorCode;
    }

    public ProductDetailImageException(ProductDetailImageErrorCode errorCode, Throwable cause) {
        super(errorCode.getMessage(), cause);
        this.errorCode = errorCode;
    }
}
