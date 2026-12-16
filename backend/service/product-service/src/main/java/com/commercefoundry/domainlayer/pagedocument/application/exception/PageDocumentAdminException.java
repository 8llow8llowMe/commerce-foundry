package com.commercefoundry.domainlayer.pagedocument.application.exception;

import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import lombok.Getter;

@Getter
public final class PageDocumentAdminException extends RuntimeException {
    private final PageDocumentErrorCode errorCode;
    /** 미리보기 동시 읽기 포화. 스토리지 장애와 같은 503 030 이지만 핸들러가 {@code Retry-After} 를 붙인다 */
    private final boolean busy;

    public PageDocumentAdminException(PageDocumentException cause) {
        this(toErrorCode(cause.reason()), cause);
    }

    private PageDocumentAdminException(PageDocumentErrorCode errorCode, PageDocumentException cause) {
        super(errorCode.getMessage(), cause);
        this.errorCode = errorCode;
        this.busy = cause.reason() == PageDocumentException.Reason.PREVIEW_BUSY;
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
            case UPLOAD_KEY -> PageDocumentErrorCode.UPLOAD_KEY;
            case IMAGE_FORMAT -> PageDocumentErrorCode.IMAGE_FORMAT;
            case IMAGE_SIZE -> PageDocumentErrorCode.IMAGE_SIZE;
            case UPLOAD_NOT_FOUND -> PageDocumentErrorCode.UPLOAD_NOT_FOUND;
            case ASSET_NOT_FOUND -> PageDocumentErrorCode.ASSET_NOT_FOUND;
            case UPLOAD_CHANGED -> PageDocumentErrorCode.UPLOAD_CHANGED;
            // 확정 흐름이 다시 읽어 판정한다. 그래도 새어 나오면 재시도할 수 있는 일시 장애로 답한다
            case ASSET_DUPLICATE, IMAGE_STORAGE, PREVIEW_BUSY -> PageDocumentErrorCode.IMAGE_STORAGE;
        };
    }
}
