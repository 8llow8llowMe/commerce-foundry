package com.commercefoundry.domainlayer.product.application.info;

/**
 * 관리 이미지 교체 결과 (#678). 개수는 {@code replacedImages} 를 빼면 고유 주소가 아니라 국문 · 영문 본문의 참조 수다.
 *
 * @param version 교체 뒤 상품 버전. 교체가 0건이면 저장하지 않아 요청한 버전 그대로다
 * @param replacedImages 이번 요청에서 참조가 하나 이상 바뀐 승인(원본 해시)의 수
 * @param unresolvedReferences 결과 본문에 남은, 우리 공개 이미지가 아닌 {@code img[src]} 참조 수 — 출처 조회와 같은 규칙으로 센다
 * @param unconfirmedReferences 승인은 있지만 관리 객체가 없거나 승인한 내용과 달라 원문을 둔 참조 수. {@code unresolvedReferences} 에 포함된다
 * @param sanitized 교체한 본문을 저장 전에 정제하면서 허용 목록 밖의 내용이 빠졌다
 */
public record ProductDetailImageReplacementInfo(
    long productId, long version, int replacedReferences, int replacedImages, int unresolvedReferences, int unconfirmedReferences, boolean sanitized
) {
}
