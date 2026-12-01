package com.commercefoundry.domainlayer.cart.domain.model;

import java.time.Instant;
import java.util.UUID;

/** 회원 장바구니의 마지막 변경 회차와 outbox 기록·주문 생성 중단 시각. */
public record CartAbandonmentState(UUID generation, Instant lastActivityAt, Instant triggerRecordedAt, Instant checkoutInvalidatedAt) {

    public boolean isEligible(UUID expectedGeneration, Instant cutoff) {
        return generation.equals(expectedGeneration) && triggerRecordedAt == null && checkoutInvalidatedAt == null && !lastActivityAt.isAfter(cutoff);
    }
}
