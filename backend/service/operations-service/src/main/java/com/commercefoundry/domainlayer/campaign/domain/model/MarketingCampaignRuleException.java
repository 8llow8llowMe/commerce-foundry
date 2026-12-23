package com.commercefoundry.domainlayer.campaign.domain.model;

/** 캠페인 규칙 위반 (#230). 업무 오류 코드는 Processor 가 붙인다 ({@code coding-conventions.md} §8-1). */
public class MarketingCampaignRuleException extends RuntimeException {

    public enum Reason {
        /** 읽은 뒤 다른 운영자가 먼저 바꿨다 */
        VERSION_CONFLICT,
        /** 현재 상태에서 할 수 없는 수정 · 전이 */
        STATUS_NOT_ALLOWED,
        /** 발송 조건이 정해지지 않은 시나리오 */
        SCENARIO_NOT_RESERVABLE
    }

    private final Reason reason;

    public MarketingCampaignRuleException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
