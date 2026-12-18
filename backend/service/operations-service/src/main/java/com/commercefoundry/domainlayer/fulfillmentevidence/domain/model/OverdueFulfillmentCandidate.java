package com.commercefoundry.domainlayer.fulfillmentevidence.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * 주문 원천이 출고 대기로 본 후보 한 건 (#224 P1-3). 송장 등록 · 실제 출고 여부는 이 값이 말하지 않는다.
 *
 * @param orderId 주문 아이디(양수)
 * @param approvedAt 확정 결제 원승인 시각(마이크로초 정밀도)
 */
public record OverdueFulfillmentCandidate(long orderId, Instant approvedAt) {

    public OverdueFulfillmentCandidate {
        if (orderId <= 0) {
            throw new IllegalArgumentException("orderId");
        }
        Objects.requireNonNull(approvedAt, "approvedAt");
    }
}
