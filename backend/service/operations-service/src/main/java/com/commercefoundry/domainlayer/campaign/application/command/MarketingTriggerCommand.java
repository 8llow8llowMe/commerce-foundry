package com.commercefoundry.domainlayer.campaign.application.command;

import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDelivery;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import java.util.Objects;

/**
 * 마케팅 시나리오 트리거 (#230 PR-C1) — 다른 서비스가 발행한 트리거 이벤트 한 건. 회원 아이디 · 대상 키만 있고 개인정보는 없다.
 *
 * @param subjectKey 시나리오 안의 대상 키 — {@link MarketingDelivery#validSubjectKey} 형식
 */
public record MarketingTriggerCommand(MarketingScenario scenario, long memberId, String subjectKey) {

    public MarketingTriggerCommand {
        Objects.requireNonNull(scenario, "scenario");
        if (memberId <= 0) {
            throw new IllegalArgumentException("회원 아이디는 양수여야 합니다.");
        }
        if (!MarketingDelivery.validSubjectKey(subjectKey)) {
            throw new IllegalArgumentException("subjectKey 형식이 아닙니다.");
        }
    }
}
