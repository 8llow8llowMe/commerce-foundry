package com.commercefoundry.domainlayer.pagedocument.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum PageDocumentErrorCode {
    NOT_FOUND("PAGE_DOCUMENT_001", "조회할 페이지 문서가 없습니다.", HttpStatus.NOT_FOUND),
    UPLOAD_NOT_FOUND("PAGE_DOCUMENT_002", "업로드 이미지를 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    ASSET_NOT_FOUND("PAGE_DOCUMENT_003", "페이지 이미지를 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    SLUG_CONFLICT("PAGE_DOCUMENT_020", "이미 사용 중인 페이지 slug입니다.", HttpStatus.CONFLICT),
    VERSION_CONFLICT("PAGE_DOCUMENT_021", "초안이 변경 중이거나 이미 변경되었습니다. 최신 버전을 다시 조회해 주세요.", HttpStatus.CONFLICT),
    UPLOAD_CHANGED("PAGE_DOCUMENT_022", "업로드가 변경되었습니다. 다시 확정해 주세요.", HttpStatus.CONFLICT),
    IMAGE_STORAGE("PAGE_DOCUMENT_030", "페이지 이미지 저장소를 사용할 수 없습니다.", HttpStatus.SERVICE_UNAVAILABLE),
    SLUG("PAGE_DOCUMENT_101", "페이지 slug는 소문자·숫자와 하이픈으로 구성된 1~80자여야 합니다.", HttpStatus.BAD_REQUEST),
    TITLE("PAGE_DOCUMENT_102", "페이지 제목은 허용된 문자로 구성된 1~100자여야 합니다.", HttpStatus.BAD_REQUEST),
    DOCUMENT_SIZE("PAGE_DOCUMENT_103", "페이지 문서는 UTF-8 기준 64 KiB 이하여야 합니다.", HttpStatus.BAD_REQUEST),
    DOCUMENT_STRUCTURE("PAGE_DOCUMENT_104", "페이지 문서의 블록 또는 서식 구조가 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    SCHEMA_VERSION("PAGE_DOCUMENT_105", "지원하지 않는 페이지 문서 스키마입니다.", HttpStatus.BAD_REQUEST),
    PRODUCT_REFERENCE("PAGE_DOCUMENT_106", "참조한 상품을 찾을 수 없습니다.", HttpStatus.BAD_REQUEST),
    LOOK_REFERENCE("PAGE_DOCUMENT_107", "참조한 룩을 찾을 수 없습니다.", HttpStatus.BAD_REQUEST),
    AUTHOR("PAGE_DOCUMENT_110", "초안 작성자를 확인할 수 없습니다.", HttpStatus.BAD_REQUEST),
    ASSET_REFERENCE("PAGE_DOCUMENT_112", "참조한 페이지 이미지를 사용할 수 없습니다.", HttpStatus.BAD_REQUEST),
    UPLOAD_KEY("PAGE_DOCUMENT_113", "업로드 키 형식이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    IMAGE_FORMAT("PAGE_DOCUMENT_114", "JPEG, PNG, WebP 이미지만 허용됩니다.", HttpStatus.BAD_REQUEST),
    IMAGE_SIZE("PAGE_DOCUMENT_115", "이미지는 1바이트 이상 10MiB 이하여야 합니다.", HttpStatus.BAD_REQUEST);

    private final String code;
    private final String message;
    private final HttpStatus status;
}
