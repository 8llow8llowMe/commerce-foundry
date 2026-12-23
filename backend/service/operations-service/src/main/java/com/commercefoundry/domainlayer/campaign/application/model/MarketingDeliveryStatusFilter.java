package com.commercefoundry.domainlayer.campaign.application.model;

import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;

/** 캠페인별 발송 이력의 상태 조건 ({@code @RequestParam}). 값은 {@link MarketingDeliveryStatus} 와 같다 — 컨트롤러가 domain 타입을 쓰지 않는다 (H1). */
public enum MarketingDeliveryStatusFilter {

    SCHEDULED,
    STUB_ACCEPTED,
    SKIPPED_NO_CONSENT,
    TEST_ACCEPTED,
    CHANNEL_REJECTED,
    OUTCOME_UNKNOWN,
    SKIPPED_CART_INACTIVE;

    public MarketingDeliveryStatus toStatus() {
        return MarketingDeliveryStatus.valueOf(name());
    }
}
