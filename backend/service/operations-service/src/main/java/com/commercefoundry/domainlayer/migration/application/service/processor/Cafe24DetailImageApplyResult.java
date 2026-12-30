package com.commercefoundry.domainlayer.migration.application.service.processor;

/**
 * 반영 작업의 확정 결과 JSON. 마지막 시도의 응답이다 — 앞 시도가 본문을 바꾸고 응답만 잃었으면 {@code replaced} 는 0 이다.
 *
 * @param version 반영 뒤 상품 버전
 * @param promoted 이번 시도가 공개 키로 옮긴 이미지 수. 이미 공개돼 있던 이미지는 세지 않는다
 */
record Cafe24DetailImageApplyResult(
    int schemaVersion, String productId, String transferJobId, long version, long replaced, long unresolved, long unconfirmed, boolean sanitized, int promoted
) {

    static final int SCHEMA_VERSION = 2;
}
