package com.commercefoundry.domainlayer.campaign.application.port.in;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingTriggerCommand;

/** 마케팅 시나리오 트리거 수신 (#230 PR-C1) — 트리거 이벤트 컨슈머가 부른다. */
public interface MarketingTriggerUseCase {

    /**
     * 발행 원천과 수신 범위가 미확정인 신상품 입력과 쿠폰 발급 근거가 미확정인 쿠폰 시나리오 입력은 제외한다. 수신 동의가 있는 회원만 발송을 예약한다. 같은 시나리오 · 회원 · 대상이 이미 예약돼 있으면 그대로 둔다.
     *
     * @throws com.commercefoundry.domainlayer.campaign.application.exception.CampaignException {@code CAMPAIGN_001} 수신 동의를 확인하지 못했다 — 다시 시도한다
     */
    Outcome receive(MarketingTriggerCommand command);

    enum Outcome {
        /** 새로 예약했다 */
        SCHEDULED,
        /** 이미 예약돼 있다 — 다시 만들지 않았다 */
        ALREADY_SCHEDULED,
        /** 수신 동의가 없어 예약하지 않았다 */
        SKIPPED_NO_CONSENT,
        /** 신상품 최초 공개 원천과 수신 범위가 미확정이라 예약하지 않았다 */
        SKIPPED_UNCONFIRMED_ELIGIBILITY,
        /** 쿠폰 발급 원천 · 조건이 미확정이라 쿠폰 시나리오(생일 · 첫 구매 · 재구매)를 예약하지 않았다 */
        SKIPPED_UNCONFIRMED_COUPON,
        /** 기능이 꺼져 있어 예약하지 않았다 */
        DISABLED
    }
}
