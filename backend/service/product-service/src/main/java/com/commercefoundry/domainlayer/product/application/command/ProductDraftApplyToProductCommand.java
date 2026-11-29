package com.commercefoundry.domainlayer.product.application.command;

import java.util.Objects;
import java.util.Set;

/**
 * AI 상품 초안의 기존 상품 적용 (#797) — 운영자가 검토한 국문 상품명 · 요약 · 상세설명만 이미 등록된 상품에 덮어쓴다. 판매 상태 · 공개 여부 · 가격 · 재고 · 옵션 ·
 * 카테고리 · 이미지는 바꾸지 않는다.
 *
 * @param productId 대상 상품
 * @param version 운영자가 보고 있던 상품 버전 — 다르면 409
 * @param summary 비었으면 null
 * @param confirmedFacts 운영자가 확인했다고 체크한 속성 코드(소재 · 세탁 · 치수 · 원산지 · 인증)
 */
public record ProductDraftApplyToProductCommand(
    long draftId, long actorMemberId, long productId, long version, String name, String summary, String descriptionHtml, Set<String> confirmedFacts
) {

    public ProductDraftApplyToProductCommand {
        Objects.requireNonNull(name, "name");
        confirmedFacts = confirmedFacts == null ? Set.of() : Set.copyOf(confirmedFacts);
    }

    /** 상세설명 원문은 로그 · 예외 메시지에 싣지 않는다. */
    @Override
    public String toString() {
        return "ProductDraftApplyToProductCommand[draftId=" + draftId + ", productId=" + productId + ", version=" + version + "]";
    }
}
