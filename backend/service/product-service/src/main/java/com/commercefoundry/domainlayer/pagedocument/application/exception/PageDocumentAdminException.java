package com.commercefoundry.domainlayer.pagedocument.application.exception;

import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import lombok.Getter;

@Getter
public final class PageDocumentAdminException extends RuntimeException {
    private final PageDocumentErrorCode errorCode;

    public PageDocumentAdminException(PageDocumentException cause) {
        this(toErrorCode(cause.reason()), cause);
    }

    private PageDocumentAdminException(PageDocumentErrorCode errorCode, PageDocumentException cause) {
        super(errorCode.getMessage(), cause);
        this.errorCode = errorCode;
    }

    private static PageDocumentErrorCode toErrorCode(PageDocumentException.Reason reason) {
        return switch (reason) {
            case NOT_FOUND -> PageDocumentErrorCode.NOT_FOUND;
            case SLUG_CONFLICT -> PageDocumentErrorCode.SLUG_CONFLICT;
            case VERSION_CONFLICT -> PageDocumentErrorCode.VERSION_CONFLICT;
            case SLUG -> PageDocumentErrorCode.SLUG;
            case TITLE -> PageDocumentErrorCode.TITLE;
            case DOCUMENT_SIZE -> PageDocumentErrorCode.DOCUMENT_SIZE;
            case DOCUMENT_STRUCTURE -> PageDocumentErrorCode.DOCUMENT_STRUCTURE;
            case SCHEMA_VERSION -> PageDocumentErrorCode.SCHEMA_VERSION;
            case PRODUCT_REFERENCE -> PageDocumentErrorCode.PRODUCT_REFERENCE;
            case LOOK_REFERENCE -> PageDocumentErrorCode.LOOK_REFERENCE;
            case ASSET_REFERENCE -> PageDocumentErrorCode.ASSET_REFERENCE;
            case AUTHOR -> PageDocumentErrorCode.AUTHOR;
        };
    }
}
