package com.commercefoundry.domainlayer.adminaudit.application.model;

/**
 * product-service 어드민 쓰기 감사 행위 (#163). 상수 이름이 그대로 {@code admin.audit} 줄의 {@code action} 이다 — 로그 검색 키라 한번 정한 이름을 바꾸지 않는다.
 * 컨트롤러의 {@code @AdminAudited.action()} 집합과 이 enum 의 값 집합이 같아야 한다({@code ProductAdminAuditDeclarationTest}).
 * 형식 · 대상 규칙의 정본은 {@code security-guide.md} §11-4 다.
 */
public enum ProductAdminAuditAction {

    /** 상품 등록. 대상 {@code product:<id>} — 만들지 못했으면 {@code -} */
    PRODUCT_CREATE,

    /** 상품 이미지 업로드 자리 발급. 대상 {@code product-image-upload:<token>} — 발급하지 못했으면 {@code -} */
    PRODUCT_IMAGE_UPLOAD_ISSUE,

    /** 상품 기본 정보 수정. 대상 {@code product:<id>} */
    PRODUCT_UPDATE,

    PRODUCT_OPTIONS_REPLACE,

    /** 맞춤 제작 설정 전체 교체 (#9 PR-B). 대상 {@code product:<id>} */
    PRODUCT_CUSTOM_ORDER_REPLACE,

    /** 상품 상세 콘텐츠 블록 전체 교체 (#810). 대상 {@code product:<id>} — 블록 제목 · 본문 · 모델 정보는 싣지 않는다 */
    PRODUCT_CONTENT_BLOCKS_REPLACE,

    PRODUCT_IMAGES_REPLACE,

    /** 상품 기본 판매가 · 정가 전체 교체. 대상 {@code product:<id>} */
    PRODUCT_PRICING_REPLACE,

    /** 추가 통화 가격 병합 편집 (#20 B2). 대상 {@code product:<id>} — 통화 · 금액 · SKU 아이디는 싣지 않는다 */
    PRODUCT_CURRENCY_PRICES_UPDATE,

    /** 상품 대표·진열 카테고리 전체 교체. 대상 {@code product:<id>} */
    PRODUCT_CATEGORIES_REPLACE,

    /** 상품 soft delete. 대상 {@code product:<id>} */
    PRODUCT_DELETE,

    /** 대상 {@code category:<id>} — 만들지 못했으면 {@code -} */
    CATEGORY_CREATE,
    /** 대상 {@code category:<id>} */
    CATEGORY_UPDATE,
    /** 대상 {@code category:<id>} */
    CATEGORY_DELETE,
    /** 대상 {@code size-chart-template:<id>} — 만들지 못했으면 {@code -} */
    SIZE_CHART_TEMPLATE_CREATE,
    /** 대상 {@code size-chart-template:<id>} */
    SIZE_CHART_TEMPLATE_UPDATE,
    /** 대상 {@code size-chart-template:<id>} */
    SIZE_CHART_TEMPLATE_DELETE,
    /** 상품 사이즈표 전체 교체(없으면 생성). 대상 {@code product:<productId>} */
    PRODUCT_SIZE_CHART_REPLACE,
    /** 초안 생성 요청. 대상 product:<productId> */
    SIZE_CHART_DRAFT_CREATE,
    /** 초안 결과 새로고침. 대상 size-chart-draft:<draftId> */
    SIZE_CHART_DRAFT_REFRESH,
    /** 검토한 초안 적용. 대상 size-chart-draft:<draftId> */
    SIZE_CHART_DRAFT_APPLY,
    /** 초안 일괄 제출(#737). 대상 고정 키 {@code size-chart-draft:batch} — 상품 아이디 목록은 싣지 않고, 항목마다 SIZE_CHART_DRAFT_CREATE 줄을 따로 남긴다 */
    SIZE_CHART_DRAFT_BATCH_CREATE,
    MEDIA_IMAGE_UPLOAD_ISSUE,
    MEDIA_IMAGE_UPLOAD_CONFIRM,
    /** 전시 영상 업로드 발급 (#796). 대상 {@code media-upload:<UUID>} — 식별자가 없는 실패는 {@code -} */
    MEDIA_VIDEO_UPLOAD_ISSUE,
    /** 전시 영상 업로드 확정 (#796). 대상 {@code media-upload:<UUID>} — 키 형식이 틀린 실패는 {@code -} */
    MEDIA_VIDEO_UPLOAD_CONFIRM,
    /** 대용량 업로드 세션과 조각 작업. 대상 multipart-upload:<UUID> */
    MULTIPART_UPLOAD_CREATE,
    MULTIPART_UPLOAD_PART_ISSUE,
    MULTIPART_UPLOAD_COMPLETE,
    MULTIPART_UPLOAD_CANCEL,

    /** 메인 전시 섹션 생성 (#163 PR-C). 대상 {@code display-section:<id>} — 만들지 못했으면 {@code -} */
    DISPLAY_SECTION_CREATE,
    /** 메인 전시 섹션 전체 교체. 대상 {@code display-section:<id>} */
    DISPLAY_SECTION_UPDATE,
    /** 메인 전시 섹션 삭제. 대상 {@code display-section:<id>} */
    DISPLAY_SECTION_DELETE,
    /** 메인 전시 섹션 순서 변경. 고정 대상 {@code display-section:order} — 아이디 목록은 싣지 않는다 */
    DISPLAY_SECTION_REORDER,
    /** 페이지 문서 첫 초안 생성. 대상은 page-document:<id>, 생성 실패 시 '-' */
    PAGE_DOCUMENT_CREATE,
    /** 페이지 문서 새 초안 버전 저장. 대상은 page-document:<id> */
    PAGE_DOCUMENT_SAVE,
    /** 페이지 문서 게시. 대상은 page-document:<id> */
    PAGE_DOCUMENT_PUBLISH,
    /** 게시본을 새 초안으로 복원. 대상은 page-document:<id> */
    PAGE_DOCUMENT_RESTORE,
    /** 페이지 이미지 업로드 발급 (#75). 대상은 업로드 키가 아니라 경로의 page-document:<id> — 키 · 서명 URL · MIME · 크기는 싣지 않는다 */
    PAGE_IMAGE_UPLOAD_ISSUE,
    /**
     * 페이지 이미지 업로드 확정 (#75). 대상은 page-document:<id>. 업로드 키 · 자산 아이디 · 객체 키는 싣지 않는다.
     * 경로의 키 형식 검증(400 PAGE_DOCUMENT_113)에 걸린 요청은 Facade 에 닿지 않아 남지 않는다
     */
    PAGE_IMAGE_UPLOAD_CONFIRM,
    /** 룩 생성 (#163 PR-C). 대상 {@code look:<id>} — 만들지 못했으면 {@code -} */
    LOOK_CREATE,
    /** 룩 전체 교체. 대상 {@code look:<id>} */
    LOOK_UPDATE,
    /** 룩 삭제. 대상 {@code look:<id>} */
    LOOK_DELETE,
    /** 룩 순서 변경. 고정 대상 {@code look:order} — 아이디 목록은 싣지 않는다 */
    LOOK_REORDER,
    /** 재고 조정 (#163 PR-C′). 대상 {@code sku:<skuId>} — 수량 · 관리 여부 · 사유 · 메모는 싣지 않는다(정본은 조정 이력 표) */
    STOCK_ADJUST,
    /** SKU 원가 이력 추가 (#163 PR-C′). 대상 {@code sku:<skuId>} — 금액 · 통화 · 유형 · 적용 시각 · 사유는 싣지 않는다(정본은 원가 이력 표) */
    SKU_COST_CREATE,
    /** AI 상품 초안 생성 (#163 PR-C′). 대상 {@code product-draft:<id>} — 만들지 못했으면 {@code -} */
    PRODUCT_DRAFT_CREATE,
    /** AI 상품 초안 거절 (#163 PR-C′). 대상 {@code product-draft:<id>} — 이미 거절한 초안의 재전송(그대로 200)도 {@code SUCCESS} */
    PRODUCT_DRAFT_REJECT,
    /** AI 상품 초안 생성 시작 · 재시도 (#359 PR-B1). 대상 {@code product-draft:<id>} — 이미 생성 중이라 그대로 200 인 재전송도 {@code SUCCESS}. 회차 · 작업은 싣지 않는다 */
    PRODUCT_DRAFT_GENERATE,
    /** AI 상품 초안 생성 결과 확인. 대상은 초안 아이디다. */
    PRODUCT_DRAFT_REFRESH,
    /** AI 상품 초안 재생성 (#359 B3). 대상 {@code product-draft:<id>} — 이미 다음 회차를 시작해 그대로 200 인 재전송도 {@code SUCCESS}. 회차 · 작업은 싣지 않는다 */
    PRODUCT_DRAFT_REGENERATE,
    /** AI 상품 초안 적용 (#359 C2). 대상 {@code product-draft:<id>} — 같은 검토 값의 재시도(같은 상품 재생)도 {@code SUCCESS}. 만든 상품 · 검토 값은 싣지 않는다 */
    PRODUCT_DRAFT_APPLY,
    /** AI 상품 초안의 기존 상품 적용 (#797). 대상 {@code product-draft:<id>} — 같은 검토 값의 재시도(상품을 다시 바꾸지 않는 재생)도 {@code SUCCESS}. 대상 상품 · 검토 값은 싣지 않는다 */
    PRODUCT_DRAFT_APPLY_TO_PRODUCT
}
