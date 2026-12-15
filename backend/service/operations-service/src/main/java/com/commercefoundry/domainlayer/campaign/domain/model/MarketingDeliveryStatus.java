package com.commercefoundry.domainlayer.campaign.domain.model;

/** 마케팅 예약의 자동 실행 상태. 실제 고객 도달을 뜻하는 상태는 없다. */
public enum MarketingDeliveryStatus {
    /** 예약됨 — 예약 시각에 실행한다 */
    SCHEDULED,
    /** 스텁 채널의 정상 반환 */
    STUB_ACCEPTED,
    /** 실행 직전 수신 동의가 없어 멈춤 */
    SKIPPED_NO_CONSENT,
    /** 합성 채널의 성공 응답 */
    TEST_ACCEPTED,
    /** 채널이 명시적으로 거절함 */
    CHANNEL_REJECTED,
    /** 호출 결과를 확정할 수 없어 자동 재호출을 닫음 */
    OUTCOME_UNKNOWN,
    /** 실행 직전 장바구니 회차가 바뀌었거나 비었거나 주문으로 끝나 멈춤 — 장바구니 이탈 시나리오만 */
    SKIPPED_CART_INACTIVE;

    public boolean finished() {
        return this != SCHEDULED;
    }
}
