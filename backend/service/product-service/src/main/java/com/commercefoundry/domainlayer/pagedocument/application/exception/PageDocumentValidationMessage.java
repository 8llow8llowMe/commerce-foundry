package com.commercefoundry.domainlayer.pagedocument.application.exception;

public final class PageDocumentValidationMessage {
    public static final String SLUG_REQUIRED = "PAGE_DOCUMENT_101:페이지 slug를 입력해 주세요.";
    public static final String TITLE_REQUIRED = "PAGE_DOCUMENT_102:페이지 제목을 입력해 주세요.";
    public static final String DOCUMENT_REQUIRED = "PAGE_DOCUMENT_104:페이지 문서를 입력해 주세요.";
    public static final String VERSION_POSITIVE = "PAGE_DOCUMENT_108:현재 초안 버전은 양의 정수여야 합니다.";
    public static final String PAGE_ID_POSITIVE = "PAGE_DOCUMENT_109:페이지 아이디는 양의 정수여야 합니다.";

    public static final String HISTORY_PAGE_MIN = "PRODUCT_101:page 는 0 이상이어야 합니다.";
    public static final String HISTORY_SIZE_RANGE = "PRODUCT_102:size 는 1 이상 100 이하여야 합니다.";
    public static final String HISTORY_VERSION_POSITIVE = "PAGE_DOCUMENT_111:조회할 버전 번호는 양의 정수여야 합니다.";

    private PageDocumentValidationMessage() {
    }
}
