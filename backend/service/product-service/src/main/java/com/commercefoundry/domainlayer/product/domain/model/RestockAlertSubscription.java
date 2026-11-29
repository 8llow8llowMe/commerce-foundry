package com.commercefoundry.domainlayer.product.domain.model;

import java.time.Instant;

/**
 * 고객의 재입고 알림 신청(#229 ③). 회원 × SKU 하나에 한 행이며 발송 · 동의 판정은 하지 않는다(operations #230 몫).
 * 재입고 트리거(③-2)는 이 행을 발행과 같은 트랜잭션에서 지우고, 신청 아이디를 대상 키에 넣어 다시 신청하면 새 알림이 되게 한다.
 *
 * @param createdAt 신청 시각. 아직 저장 전이면 null
 */
public record RestockAlertSubscription(long id, long memberId, long skuId, Instant createdAt) {

    /** 회원 한 명이 동시에 걸어 둘 수 있는 신청 수 상한 — 남용으로 한 번에 대량 발송이 생기지 않게 한다. */
    public static final int MAX_PER_MEMBER = 100;

    public RestockAlertSubscription {
        if (id <= 0 || memberId <= 0 || skuId <= 0) {
            throw new IllegalArgumentException("신청 · 회원 · SKU 아이디는 양수여야 합니다.");
        }
    }

    public static RestockAlertSubscription request(long id, long memberId, long skuId) {
        return new RestockAlertSubscription(id, memberId, skuId, null);
    }
}
