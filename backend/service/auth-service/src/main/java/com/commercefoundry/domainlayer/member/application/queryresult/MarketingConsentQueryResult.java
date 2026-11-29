package com.commercefoundry.domainlayer.member.application.queryresult;

import java.util.Set;

/**
 * @param agreedMemberIds 최신 마케팅 동의가 true 인 활성 고객
 * @param nightAgreedMemberIds 그중 최신 야간 수신 동의도 true 인 고객 (#230 C2) — 마케팅 동의 없는 야간 동의는 넣지 않는다
 */
public record MarketingConsentQueryResult(Set<Long> agreedMemberIds, Set<Long> nightAgreedMemberIds) {

    public MarketingConsentQueryResult {
        agreedMemberIds = Set.copyOf(agreedMemberIds);
        nightAgreedMemberIds = Set.copyOf(nightAgreedMemberIds);
    }

    public MarketingConsentQueryResult(Set<Long> agreedMemberIds) {
        this(agreedMemberIds, Set.of());
    }
}
