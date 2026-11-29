package com.commercefoundry.domainlayer.member.application.port.out;

import com.commercefoundry.domainlayer.member.application.queryresult.MarketingConsentQueryResult;
import com.commercefoundry.domainlayer.member.application.queryresult.MarketingReconfirmTargetQueryResult;
import java.time.Instant;
import java.util.List;

public interface MarketingConsentQueryPort {

    MarketingConsentQueryResult findLatestAgreedCustomers(List<Long> memberIds);

    /** 최신 마케팅 동의가 {@code agreedBefore} 보다 이른 활성 고객 — {@code afterMemberId} 다음부터 {@code size} 명 (#230 C2). */
    MarketingReconfirmTargetQueryResult findReconfirmTargets(Instant agreedBefore, long afterMemberId, int size);
}
