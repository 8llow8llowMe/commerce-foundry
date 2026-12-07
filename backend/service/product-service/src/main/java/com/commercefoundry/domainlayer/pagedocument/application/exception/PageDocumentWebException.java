package com.commercefoundry.domainlayer.pagedocument.application.exception;

import lombok.Getter;

@Getter
public final class PageDocumentWebException extends RuntimeException {
    private final PageDocumentErrorCode errorCode;

    public PageDocumentWebException(PageDocumentErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }
}
