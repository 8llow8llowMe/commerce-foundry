package com.commercefoundry.domainlayer.product.application.command;

import java.util.Map;

/**
 * 승인된 관리 이미지로 상품 본문의 원본 참조를 바꾼다 (#678).
 *
 * @param version   호출자가 읽은 상품 버전 — 다르면 409
 * @param approvals 원본 주소의 SHA-256 → 관리 키
 */
public record ProductDetailImageReplacementCommand(long productId, long version, Map<String, String> approvals) {

    public ProductDetailImageReplacementCommand {
        approvals = Map.copyOf(approvals);
    }

    /** 관리 키를 로그 · 오류에 남기지 않는다. */
    @Override
    public String toString() {
        return "ProductDetailImageReplacementCommand[productId=" + productId + ", version=" + version + ", approvals=" + approvals.size() + "]";
    }
}
