package com.commercefoundry.domainlayer.product.application.port.out;

import com.commercefoundry.domainlayer.product.domain.model.RestockAlertSubscription;
import java.time.Instant;
import java.util.List;

public interface RestockAlertEventPort {

    /**
     * 재입고된 SKU 의 신청자마다 마케팅 트리거(시나리오 {@code RESTOCK})를 outbox 에 쓴다. 호출자 트랜잭션에 합류한다 — 재고 조정과 함께 커밋된다.
     * 발송 · 수신 동의 판정은 하지 않는다(operations #230).
     */
    void restocked(List<RestockAlertSubscription> subscriptions, Instant occurredAt);
}
