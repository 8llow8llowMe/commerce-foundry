package com.commercefoundry.domainlayer.member.application.queryresult;

import java.time.Instant;
import java.util.List;

/** 수신 동의 재확인 대상 한 쪽 (#230 C2) — 회원 아이디 오름차순. 연락처 · 이름은 없다. */
public record MarketingReconfirmTargetQueryResult(List<Target> targets) {

    public MarketingReconfirmTargetQueryResult {
        targets = List.copyOf(targets);
    }

    /** @param agreedAt 최신 마케팅 동의 시각 */
    public record Target(long memberId, Instant agreedAt) {
    }
}
