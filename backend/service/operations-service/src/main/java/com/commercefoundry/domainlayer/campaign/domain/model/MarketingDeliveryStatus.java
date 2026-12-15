package com.commercefoundry.domainlayer.campaign.domain.model;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;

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

    /**
     * 회원별 발송 빈도 제한이 세는 상태인가 (#230) — 채널 호출을 시작한 예약이다. 결과 미확정({@code OUTCOME_UNKNOWN})도 고객에게 닿았을 수 있어 보수적으로 센다.
     * 명시적 거절 · 미발송 종료 · 예약 중은 세지 않는다. 새 상태를 더하면 여기서 컴파일이 멈춘다 — 셀지 정한다.
     */
    public boolean countsTowardFrequencyCap() {
        return switch (this) {
            case STUB_ACCEPTED, TEST_ACCEPTED, OUTCOME_UNKNOWN -> true;
            case SCHEDULED, SKIPPED_NO_CONSENT, CHANNEL_REJECTED, SKIPPED_CART_INACTIVE -> false;
        };
    }

    /** {@link #countsTowardFrequencyCap()} 가 참인 상태 전부. */
    public static Set<MarketingDeliveryStatus> frequencyCapCounted() {
        EnumSet<MarketingDeliveryStatus> counted = EnumSet.noneOf(MarketingDeliveryStatus.class);
        Arrays.stream(values()).filter(MarketingDeliveryStatus::countsTowardFrequencyCap).forEach(counted::add);
        return counted;
    }
}
