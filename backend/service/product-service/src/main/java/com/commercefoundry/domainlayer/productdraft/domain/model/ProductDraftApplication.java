package com.commercefoundry.domainlayer.productdraft.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * 초안을 상품으로 적용한 기록 (#359 C2). 적용한 운영자와 만든 상품, 운영자가 보낸 검토 값의 hash 다 — 같은 hash 의 재시도는 같은 상품을 돌려주고,
 * 다른 hash 는 409 다. 어떤 회차 · 작업의 제안이었는지는 초안의 생성 회차({@link ProductDraftGeneration})가 그대로 남는다.
 *
 * @param productId 적용으로 만든 상품
 * @param appliedByMemberId 적용한 어드민 (토큰의 memberId)
 * @param appliedAt 적용 시각
 * @param requestHash 검토 값(상품 등록 본문 · 대체 텍스트 · 확인한 속성) 정규 JSON 의 SHA-256 소문자 hex 64자
 */
public record ProductDraftApplication(long productId, long appliedByMemberId, Instant appliedAt, String requestHash) {

    public ProductDraftApplication {
        Objects.requireNonNull(appliedAt, "appliedAt");
        Objects.requireNonNull(requestHash, "requestHash");
        if (productId <= 0 || appliedByMemberId <= 0 || !requestHash.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("적용 기록이 올바르지 않습니다.");
        }
    }

    /** 같은 검토 값의 재시도인가. */
    public boolean sameRequest(String hash) {
        return requestHash.equals(hash);
    }
}
