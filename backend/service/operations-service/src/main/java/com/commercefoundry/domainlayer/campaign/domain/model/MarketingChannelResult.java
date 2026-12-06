package com.commercefoundry.domainlayer.campaign.domain.model;

/** 채널의 합성 응답 분류. 어느 값도 고객에게 도달했다는 증거가 아니다. */
public enum MarketingChannelResult {
    STUB_ACCEPTED,
    TEST_ACCEPTED,
    REJECTED,
    UNKNOWN
}
