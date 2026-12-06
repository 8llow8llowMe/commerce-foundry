package com.commercefoundry.domainlayer.pagedocument.application.exception;

public final class PageDocumentValidationMessage {
    public static final String SLUG_REQUIRED = "PAGE_DOCUMENT_101:페이지 slug를 입력해 주세요.";
    public static final String TITLE_REQUIRED = "PAGE_DOCUMENT_102:페이지 제목을 입력해 주세요.";
    public static final String DOCUMENT_REQUIRED = "PAGE_DOCUMENT_104:페이지 문서를 입력해 주세요.";
    public static final String VERSION_POSITIVE = "PAGE_DOCUMENT_108:현재 초안 버전은 양의 정수여야 합니다.";
    public static final String PAGE_ID_POSITIVE = "PAGE_DOCUMENT_109:페이지 아이디는 양의 정수여야 합니다.";

    private PageDocumentValidationMessage() {
    }
}
