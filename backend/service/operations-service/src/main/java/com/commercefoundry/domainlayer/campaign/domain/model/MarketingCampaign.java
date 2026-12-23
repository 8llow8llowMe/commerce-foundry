package com.commercefoundry.domainlayer.campaign.domain.model;

import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaignRuleException.Reason;
import java.util.Objects;

/**
 * 시나리오별 마케팅 캠페인 (#230). 시나리오는 생성 뒤 바꾸지 않는다. 같은 시나리오의 ACTIVE 는 하나뿐이다(DB 유니크 키).
 *
 * <p>쓰기는 화면이 읽은 버전을 함께 받는다. <b>이미 목표 상태면 버전이 낡아도 그대로 돌려준다</b> — 전이가 커밋된 뒤 응답을 잃은 재시도가 충돌로 끝나지 않는다.
 * 누가 언제 바꿨는지는 감사 줄이 정본이라 행위자 · 이력 칸을 두지 않는다.
 *
 * @param messageSubject 메시지 제목 (단순 텍스트)
 * @param messageBody 메시지 본문 (단순 텍스트). 고객 개인정보를 적지 않는다
 * @param version 낙관적 락 버전. 저장 전이면 null
 */
public record MarketingCampaign(
    long id, String name, MarketingScenario scenario, MarketingCampaignStatus status, String messageSubject, String messageBody, Long version
) {

    public MarketingCampaign {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(scenario, "scenario");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(messageSubject, "messageSubject");
        Objects.requireNonNull(messageBody, "messageBody");
    }

    /** 새 캠페인은 언제나 초안이다. 발송 조건이 정해지지 않은 시나리오도 초안은 만들 수 있다. */
    public static MarketingCampaign draft(long id, String name, MarketingScenario scenario, String messageSubject, String messageBody) {
        return new MarketingCampaign(id, name, scenario, MarketingCampaignStatus.DRAFT, messageSubject, messageBody, null);
    }

    public MarketingCampaign edit(long expectedVersion, String name, String messageSubject, String messageBody) {
        requireVersion(expectedVersion);
        if (!editable()) {
            throw new MarketingCampaignRuleException(Reason.STATUS_NOT_ALLOWED);
        }
        return new MarketingCampaign(id, name, scenario, status, messageSubject, messageBody, version);
    }

    /** 같은 시나리오에 다른 ACTIVE 가 있는지는 한 건만 보고 알 수 없다 — Processor 의 조회와 DB 유니크 키가 막는다. */
    public MarketingCampaign activate(long expectedVersion) {
        if (status == MarketingCampaignStatus.ACTIVE) {
            return this;
        }
        requireVersion(expectedVersion);
        if (status == MarketingCampaignStatus.ENDED) {
            throw new MarketingCampaignRuleException(Reason.STATUS_NOT_ALLOWED);
        }
        if (!scenario.reservable()) {
            throw new MarketingCampaignRuleException(Reason.SCENARIO_NOT_RESERVABLE);
        }
        return withStatus(MarketingCampaignStatus.ACTIVE);
    }

    public MarketingCampaign pause(long expectedVersion) {
        if (status == MarketingCampaignStatus.PAUSED) {
            return this;
        }
        requireVersion(expectedVersion);
        if (status != MarketingCampaignStatus.ACTIVE) {
            throw new MarketingCampaignRuleException(Reason.STATUS_NOT_ALLOWED);
        }
        return withStatus(MarketingCampaignStatus.PAUSED);
    }

    public MarketingCampaign end(long expectedVersion) {
        if (status == MarketingCampaignStatus.ENDED) {
            return this;
        }
        requireVersion(expectedVersion);
        return withStatus(MarketingCampaignStatus.ENDED);
    }

    public boolean editable() {
        return status.editable();
    }

    /** 이 캠페인의 상태와 시나리오만 본 판정이다. 같은 시나리오에 다른 ACTIVE 가 있으면 활성화 요청에서 거절된다. */
    public boolean activatable() {
        return (status == MarketingCampaignStatus.DRAFT || status == MarketingCampaignStatus.PAUSED) && scenario.reservable();
    }

    private MarketingCampaign withStatus(MarketingCampaignStatus next) {
        return new MarketingCampaign(id, name, scenario, next, messageSubject, messageBody, version);
    }

    private void requireVersion(long expectedVersion) {
        if (version == null || version != expectedVersion) {
            throw new MarketingCampaignRuleException(Reason.VERSION_CONFLICT);
        }
    }
}
