package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.info.MemberMarketingConsentInfo;
import com.commercefoundry.domainlayer.member.application.port.out.MarketingConsentQueryPort;
import com.commercefoundry.domainlayer.member.application.queryresult.MarketingConsentQueryResult;
import com.commercefoundry.domainlayer.member.application.info.MarketingReconfirmTargetInfo;
import com.commercefoundry.global.properties.MarketingConsentProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class MarketingConsentQueryProcessor {

    private final MarketingConsentQueryPort marketingConsentQueryPort;
    private final MarketingConsentProperties marketingConsentProperties;
    private final Clock clock;

    public List<MemberMarketingConsentInfo> query(List<Long> memberIds) {
        List<Long> distinctIds = memberIds.stream().distinct().toList();
        MarketingConsentQueryResult result = marketingConsentQueryPort.findLatestAgreedCustomers(distinctIds);
        return distinctIds.stream()
            .map(id -> new MemberMarketingConsentInfo(id, result.agreedMemberIds().contains(id), result.nightAgreedMemberIds().contains(id)))
            .toList();
    }

    /**
     * 수신 동의 재확인 대상 (#230 C2) — 최신 마케팅 동의가 재확인 주기({@code auth.marketing-consent.reconfirm-period}, 기본 2년)보다 오래된 활성 고객.
     * 주기는 UTC 날짜 기준으로 뺀다.
     */
    public List<MarketingReconfirmTargetInfo> reconfirmTargets(long afterMemberId, int size) {
        Instant agreedBefore = clock.instant().atZone(ZoneOffset.UTC).minus(marketingConsentProperties.reconfirmPeriod()).toInstant();
        return marketingConsentQueryPort.findReconfirmTargets(agreedBefore, afterMemberId, size).targets().stream()
            .map(target -> new MarketingReconfirmTargetInfo(target.memberId(), target.agreedAt())).toList();
    }
}
