package com.commercefoundry.domainlayer.pagedocument.domain.model;

public final class PageDocumentException extends RuntimeException {
    public enum Reason {
        SLUG, SLUG_CONFLICT, TITLE, DOCUMENT_SIZE, DOCUMENT_STRUCTURE, SCHEMA_VERSION, PRODUCT_REFERENCE, LOOK_REFERENCE,
        ASSET_REFERENCE, AUTHOR, NOT_FOUND, VERSION_CONFLICT,
        /** 페이지 이미지 업로드 (#75). 업로드 키 형식 · 형식(MIME · 시그니처) · 크기 */
        UPLOAD_KEY, IMAGE_FORMAT, IMAGE_SIZE,
        /** 업로드 원본이 없거나 다른 페이지 · 다른 운영자의 키다 — 둘을 구분하지 않는다 */
        UPLOAD_NOT_FOUND,
        /** 경로의 자산이 형식에 맞지 않거나 이 페이지의 자산이 아니다. 익명 조회에서는 현재 게시본이 참조하지 않는 자산도 같다 */
        ASSET_NOT_FOUND,
        /** 검증한 원본이 복사 전에 바뀌었다 */
        UPLOAD_CHANGED,
        /** 같은 업로드 키의 동시 확정이 먼저 원장에 썼다. 확정 흐름이 다시 읽어 판정하고 밖으로 내보내지 않는다 */
        ASSET_DUPLICATE,
        /** 스토리지 비활성 · 장애 · strong ETag 없음 */
        IMAGE_STORAGE,
        /**
         * 미리보기 · 익명 조회의 동시 읽기 자리가 기다려도 나지 않았거나 대기자 상한을 넘었다. 스토리지 장애와 같은 503 이지만 잠깐 뒤 다시 시도하면 된다
         */
        PREVIEW_BUSY
    }

    private final Reason reason;

    public PageDocumentException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
