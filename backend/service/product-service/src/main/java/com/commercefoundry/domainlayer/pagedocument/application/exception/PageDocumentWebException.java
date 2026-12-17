package com.commercefoundry.domainlayer.pagedocument.application.exception;

import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import lombok.Getter;

@Getter
public final class PageDocumentWebException extends RuntimeException {
    private final PageDocumentErrorCode errorCode;
    /** 익명 이미지 조회의 동시 읽기 포화. 스토리지 장애와 같은 503 030 이지만 핸들러가 {@code Retry-After} 를 붙인다 (#75) */
    private final boolean busy;

    public PageDocumentWebException(PageDocumentErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
        this.busy = false;
    }

    /** 고객 진입이 낼 수 있는 사유만 받는다. 그 밖의 사유는 고객 경로의 버그라 500 으로 드러낸다. */
    public PageDocumentWebException(PageDocumentException cause) {
        this(toErrorCode(cause), cause);
    }

    private PageDocumentWebException(PageDocumentErrorCode errorCode, PageDocumentException cause) {
        super(errorCode.getMessage(), cause);
        this.errorCode = errorCode;
        this.busy = cause.reason() == PageDocumentException.Reason.PREVIEW_BUSY;
    }

    private static PageDocumentErrorCode toErrorCode(PageDocumentException cause) {
        return switch (cause.reason()) {
            case SLUG -> PageDocumentErrorCode.SLUG;
            case NOT_FOUND -> PageDocumentErrorCode.NOT_FOUND;
            case ASSET_NOT_FOUND -> PageDocumentErrorCode.ASSET_NOT_FOUND;
            case IMAGE_STORAGE, PREVIEW_BUSY -> PageDocumentErrorCode.IMAGE_STORAGE;
            default -> throw new IllegalStateException("page document reason not expected on a customer path: " + cause.reason(), cause);
        };
    }
}
