package com.commercefoundry.domainlayer.migration.application.service.processor;

/**
 * 반영 작업의 확정 결과 JSON. 마지막 시도의 응답이다 — 앞 시도가 본문을 바꾸고 응답만 잃었으면 {@code replaced} 는 0 이다.
 *
 * @param version 반영 뒤 상품 버전
 * @param replaced 바뀐 참조 수
 * @param replacedImages 참조가 하나 이상 바뀐 승인의 수. product-service 가 알려 주지 않았으면 null 이다
 * @param promoted 이번 시도가 공개 키로 옮긴 이미지 수. 이미 공개돼 있던 이미지는 세지 않는다
 */
record Cafe24DetailImageApplyResult(
    int schemaVersion, String productId, String transferJobId, long version, long replaced, Long replacedImages, long unresolved, long unconfirmed,
    boolean sanitized, int promoted
) {

    /** 2 에는 {@code replacedImages} 가 없다. */
    static final int SCHEMA_VERSION = 3;
}
