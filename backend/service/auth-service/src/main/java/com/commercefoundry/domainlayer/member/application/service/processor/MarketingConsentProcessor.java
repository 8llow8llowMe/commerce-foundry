package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.command.MarketingConsentUpdateCommand;
import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.info.MarketingConsentInfo;
import com.commercefoundry.domainlayer.member.application.port.out.MarketingConsentEventPort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberAgreementRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.domain.model.AgreementType;
import com.commercefoundry.domainlayer.member.domain.model.MarketingConsent;
import com.commercefoundry.domainlayer.member.domain.model.MarketingConsentSource;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.MemberAgreement;
import com.commercefoundry.global.properties.AgreementProperties;
import com.commercefoundry.global.properties.MarketingConsentProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 광고성 정보 수신 동의 · 철회 (#230 C2). 동의 화면({@code PUT /members/me/marketing-consent})과 내 정보 수정의 {@code marketingAgreed} 가 같은 규칙을 쓴다 —
 * 바뀐 유형만 이력에 한 줄씩 남기고(같은 값이면 남기지 않는다), 마케팅을 철회하면 야간도 철회 행을 남긴다. 약관 버전은 서버 값이다(야간은 마케팅 약관 버전).
 *
 * <p>이력 행이 동의 · 철회 처리 결과의 기록이다(유형 · 동의 여부 · 약관 버전 · 시각). 이력을 남길 때 같은 트랜잭션에서 처리 이벤트도 outbox 에 남기고(#230 C3a),
 * 고객에게 보내는 법정 처리 결과 통지는 그 이벤트를 받은 operations 가 한다(#230 C3b).
 */
@Component
@RequiredArgsConstructor
public class MarketingConsentProcessor {

    private final MemberRepositoryPort memberRepositoryPort;
    private final MemberAgreementRepositoryPort memberAgreementRepositoryPort;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final AgreementProperties agreementProperties;
    private final Clock clock;
    private final MarketingConsentEventPort marketingConsentEventPort;
    private final MarketingConsentProperties marketingConsentProperties;

    /** 이력이 없으면(관리자 계정 등) 동의하지 않은 것이다. */
    public MarketingConsent current(long memberId) {
        return MarketingConsent.of(latest(memberId, AgreementType.MARKETING), latest(memberId, AgreementType.MARKETING_NIGHT));
    }

    /** {@code before} → {@code after} 로 바뀐 유형의 이력 행 — 마케팅 먼저, 야간 다음. 바뀐 것이 없으면 빈 목록이다(저장하지 않는다). */
    public List<MemberAgreement> historyOf(long memberId, MarketingConsent before, MarketingConsent after) {
        List<MemberAgreement> rows = new ArrayList<>(2);
        if (before.marketing() != after.marketing()) {
            rows.add(row(memberId, AgreementType.MARKETING, after.marketing()));
        }
        if (before.night() != after.night()) {
            rows.add(row(memberId, AgreementType.MARKETING_NIGHT, after.night()));
        }
        return List.copyOf(rows);
    }

    /** 이력을 남기고 같은 트랜잭션에서 처리 이벤트를 outbox 에 남긴다 — 호출한 쪽 트랜잭션에 합류한다. */
    public void append(List<MemberAgreement> rows, MarketingConsentSource source) {
        memberAgreementRepositoryPort.appendAll(rows);
        marketingConsentEventPort.changed(rows, source);
    }

    /**
     * 동의 화면의 저장. 바뀐 것이 있으면 읽은 회원 버전으로 버전을 올려 같은 화면의 동시 저장이 이력을 둘 다 남기지 않게 한다(진 쪽 {@code AUTH_004}, 이력도 롤백).
     *
     * <p>탈퇴 회원(#884)은 없는 회원과 같은 404 다 — 탈퇴 회원의 동의는 이력 · 통지 없이 회원 상태로 false 판정하므로(동의 조회 JPQL) 이력을 더 남기지 않는다.
     *
     * @throws MemberException {@link MemberErrorCode#NOT_FOUND_MEMBER} — 없거나 탈퇴했다, {@link MemberErrorCode#MEMBER_UPDATE_CONFLICT}
     */
    public MarketingConsentInfo update(long memberId, MarketingConsentUpdateCommand command) {
        Member member = memberRepositoryPort.findById(memberId)
            .filter(found -> !found.isWithdrawn())
            .orElseThrow(() -> new MemberException(MemberErrorCode.NOT_FOUND_MEMBER));
        MarketingConsent before = current(memberId);
        MarketingConsent after = before.change(command.marketing(), command.night());
        List<MemberAgreement> rows = historyOf(memberId, before, after);
        if (rows.isEmpty()) {
            return new MarketingConsentInfo(after.marketing(), after.night(), false, null);
        }
        memberRepositoryPort.incrementVersion(member);
        append(rows, MarketingConsentSource.CONSENT_SETTINGS);
        return new MarketingConsentInfo(after.marketing(), after.night(), true, clock.instant());
    }

    /** 실제 응답만 이력에 추가한다. 동의 상태가 바뀌지 않으므로 처리 결과 통지 이벤트는 발행하지 않는다. 탈퇴 고객(#884)은 없는 회원과 같다. */
    public void reconfirm(long memberId) {
        Member member = memberRepositoryPort.findById(memberId)
            .filter(found -> found.isActiveCustomer() && found.deactivatedAt() == null)
            .orElseThrow(() -> new MemberException(MemberErrorCode.NOT_FOUND_MEMBER));
        var cutoff = marketingConsentProperties.reconfirmCutoff(clock.instant());
        memberAgreementRepositoryPort.findLatest(memberId, AgreementType.MARKETING)
            .filter(MemberAgreement::agreed)
            .filter(agreement -> agreement.createdAt().isBefore(cutoff))
            .ifPresent(agreement -> {
                memberRepositoryPort.incrementVersion(member);
                memberAgreementRepositoryPort.appendAll(List.of(MemberAgreement.reconfirmationOf(snowflakeIdGenerator.generateId(), agreement)));
            });
    }

    private boolean latest(long memberId, AgreementType type) {
        return memberAgreementRepositoryPort.findLatest(memberId, type).map(MemberAgreement::agreed).orElse(false);
    }

    private MemberAgreement row(long memberId, AgreementType type, boolean agreed) {
        return new MemberAgreement(snowflakeIdGenerator.generateId(), memberId, type, agreed, agreementProperties.versions().marketing());
    }
}
