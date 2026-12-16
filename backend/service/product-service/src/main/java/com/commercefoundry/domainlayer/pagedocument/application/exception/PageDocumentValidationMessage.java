package com.commercefoundry.domainlayer.pagedocument.application.exception;

import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageFormat;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageUploadKey;

public final class PageDocumentValidationMessage {
    public static final String SLUG_REQUIRED = "PAGE_DOCUMENT_101:페이지 slug를 입력해 주세요.";
    public static final String TITLE_REQUIRED = "PAGE_DOCUMENT_102:페이지 제목을 입력해 주세요.";
    public static final String DOCUMENT_REQUIRED = "PAGE_DOCUMENT_104:페이지 문서를 입력해 주세요.";
    public static final String VERSION_POSITIVE = "PAGE_DOCUMENT_108:현재 초안 버전은 양의 정수여야 합니다.";
    public static final String PAGE_ID_POSITIVE = "PAGE_DOCUMENT_109:페이지 아이디는 양의 정수여야 합니다.";

    public static final String HISTORY_PAGE_MIN = "PRODUCT_101:page 는 0 이상이어야 합니다.";
    public static final String HISTORY_SIZE_RANGE = "PRODUCT_102:size 는 1 이상 100 이하여야 합니다.";
    public static final String HISTORY_VERSION_POSITIVE = "PAGE_DOCUMENT_111:조회할 버전 번호는 양의 정수여야 합니다.";

    /** 페이지 이미지 업로드 (#75). 확정 경로의 업로드 키는 발급 응답의 {@code UUID.확장자} basename 만 받는다. */
    public static final String UPLOAD_KEY_REGEX = PageImageUploadKey.BASENAME_REGEX;
    public static final String UPLOAD_KEY_FORMAT = "PAGE_DOCUMENT_113:업로드 키 형식이 올바르지 않습니다.";
    public static final String IMAGE_TYPE_REGEX = "(?i)\\s*image/(jpeg|png|webp)\\s*";
    public static final String IMAGE_TYPE_REQUIRED = "PAGE_DOCUMENT_114:이미지 형식을 입력해 주세요.";
    public static final String IMAGE_TYPE_FORMAT = "PAGE_DOCUMENT_114:JPEG, PNG, WebP 이미지만 허용됩니다.";
    public static final long IMAGE_MAX_BYTES = PageImageFormat.MAX_CONTENT_LENGTH;
    public static final String IMAGE_LENGTH_REQUIRED = "PAGE_DOCUMENT_115:이미지 크기를 입력해 주세요.";
    public static final String IMAGE_LENGTH_RANGE = "PAGE_DOCUMENT_115:이미지는 1바이트 이상 10MiB 이하여야 합니다.";

    private PageDocumentValidationMessage() {
    }
}
