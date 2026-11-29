package com.commercefoundry.domainlayer.member.adapter.out.persistence;

import com.commercefoundry.domainlayer.member.adapter.out.persistence.repository.MemberAgreementRepository;
import com.commercefoundry.domainlayer.member.application.port.out.MarketingConsentQueryPort;
import com.commercefoundry.domainlayer.member.application.queryresult.MarketingConsentQueryResult;
import com.commercefoundry.domainlayer.member.application.queryresult.MarketingReconfirmTargetQueryResult;
import com.commercefoundry.domainlayer.member.domain.model.AgreementType;
import com.commercefoundry.security.principal.MemberRole;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class MarketingConsentQueryAdapter implements MarketingConsentQueryPort {

    private static final List<AgreementType> CONSENT_TYPES = List.of(AgreementType.MARKETING, AgreementType.MARKETING_NIGHT);

    private final MemberAgreementRepository memberAgreementRepository;

    /** 마케팅 · 야간을 한 문장으로 읽는다 — 야간은 마케팅도 동의한 회원만 넣는다. */
    @Override
    public MarketingConsentQueryResult findLatestAgreedCustomers(List<Long> memberIds) {
        if (memberIds.isEmpty()) {
            return new MarketingConsentQueryResult(Set.of());
        }
        Set<Long> marketing = new HashSet<>();
        Set<Long> night = new HashSet<>();
        for (MemberAgreementRepository.LatestAgreed row : memberAgreementRepository.findLatestAgreed(memberIds, CONSENT_TYPES, MemberRole.CUSTOMER)) {
            (row.getAgreementType() == AgreementType.MARKETING ? marketing : night).add(row.getMemberId());
        }
        night.retainAll(marketing);
        return new MarketingConsentQueryResult(marketing, night);
    }

    @Override
    public MarketingReconfirmTargetQueryResult findReconfirmTargets(Instant agreedBefore, long afterMemberId, int size) {
        return new MarketingReconfirmTargetQueryResult(memberAgreementRepository
            .findAgreedBefore(AgreementType.MARKETING, agreedBefore, afterMemberId, MemberRole.CUSTOMER, Limit.of(size)).stream()
            .map(row -> new MarketingReconfirmTargetQueryResult.Target(row.getMemberId(), row.getAgreedAt()))
            .toList());
    }
}
