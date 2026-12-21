package com.commercefoundry.domainlayer.multipartupload.application.exception;

import lombok.Getter;

@Getter
public class MultipartUploadException extends RuntimeException {
    private final MultipartUploadErrorCode errorCode;

    public MultipartUploadException(MultipartUploadErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    public MultipartUploadException(MultipartUploadErrorCode errorCode, Object... args) {
        super(errorCode.getMessage().formatted(args));
        this.errorCode = errorCode;
    }

    public MultipartUploadException(MultipartUploadErrorCode errorCode, Throwable cause) {
        super(errorCode.getMessage(), cause);
        this.errorCode = errorCode;
    }
}
