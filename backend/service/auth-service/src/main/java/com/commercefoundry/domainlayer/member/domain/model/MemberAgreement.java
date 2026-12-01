package com.commercefoundry.domainlayer.member.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * 동의 이력 한 줄. 추가만 하고 고치거나 지우지 않는다 — 언제 어느 약관 버전에 동의 · 철회했는지가 기록이다.
 * 현재 상태는 그 회원 · 유형의 가장 최근 행이다. 마케팅 수신 동의 재확인 응답도 새 행으로 기록한다.
 *
 * @param agreed 동의했으면 true, 동의하지 않았거나 철회했으면 false
 * @param termsVersion 동의의 약관 버전 ({@code auth.agreement.versions.*}). 재확인은 기존 동의의 버전을 유지한다
 * @param createdAt 영속화할 때 기록한 시각. 저장 전에는 null
 * @param reconfirmed 수신 동의 재확인 응답이면 true. 나머지 행은 null
 */
public record MemberAgreement(
    long id, long memberId, AgreementType agreementType, boolean agreed, String termsVersion, Instant createdAt, Boolean reconfirmed
) {

    public MemberAgreement(long id, long memberId, AgreementType agreementType, boolean agreed, String termsVersion) {
        this(id, memberId, agreementType, agreed, termsVersion, null, null);
    }

    /** 수신 동의를 유지한 과거 약관 버전으로 재확인 응답을 남긴다. */
    public static MemberAgreement reconfirmationOf(long agreementId, MemberAgreement previous) {
        if (previous.agreementType() != AgreementType.MARKETING || !previous.agreed()) {
            throw new IllegalArgumentException("마케팅 동의 이력만 재확인할 수 있다");
        }
        return new MemberAgreement(agreementId, previous.memberId(), AgreementType.MARKETING, true, previous.termsVersion(), null, true);
    }

    public MemberAgreement {
        Objects.requireNonNull(agreementType, "agreementType");
        if (termsVersion == null || termsVersion.isBlank()) {
            throw new IllegalArgumentException("termsVersion 이 비었다");
        }
    }
}
