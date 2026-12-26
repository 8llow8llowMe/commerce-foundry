package com.commercefoundry.domainlayer.member.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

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
import com.commercefoundry.security.principal.MemberRole;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 광고성 정보 수신 동의 규칙 (#230 C2). */
class MarketingConsentProcessorTest {

    private static final long MEMBER_ID = 7L;
    private static final Instant NOW = Instant.parse("2026-11-29T03:00:00Z");
    private static final Instant CUTOFF = Instant.parse("2024-11-29T03:00:00Z");
    private static final Member MEMBER = Member.restore(MEMBER_ID, "customer@example.com", "$2a$10$hash", "홍길동", null, MemberRole.CUSTOMER, 2L, null);

    private final MemberRepositoryPort members = mock(MemberRepositoryPort.class);
    private final MemberAgreementRepositoryPort agreements = mock(MemberAgreementRepositoryPort.class);
    private final SnowflakeIdGenerator ids = mock(SnowflakeIdGenerator.class);
    private final MarketingConsentEventPort events = mock(MarketingConsentEventPort.class);
    private final MarketingConsentProcessor processor = new MarketingConsentProcessor(members, agreements, ids,
        new AgreementProperties(new AgreementProperties.Versions("tos", "privacy", "marketing-v2")), Clock.fixed(NOW, ZoneOffset.UTC), events,
        new MarketingConsentProperties(null));

    private void stored(boolean marketing, boolean night) {
        given(members.findById(MEMBER_ID)).willReturn(Optional.of(MEMBER));
        given(agreements.findLatest(MEMBER_ID, AgreementType.MARKETING))
            .willReturn(Optional.of(new MemberAgreement(1L, MEMBER_ID, AgreementType.MARKETING, marketing, "v1")));
        given(agreements.findLatest(MEMBER_ID, AgreementType.MARKETING_NIGHT))
            .willReturn(Optional.of(new MemberAgreement(2L, MEMBER_ID, AgreementType.MARKETING_NIGHT, night, "v1")));
    }

    @Test
    @DisplayName("상태 규칙 — 야간은 마케팅 동의가 있어야 하고, 마케팅을 철회하면 야간도 철회된다. 이력에 남은 마케팅 없는 야간 동의는 동의가 아니다")
    void consentRules() {
        assertThat(new MarketingConsent(true, true).change(false, null)).isEqualTo(new MarketingConsent(false, false));
        assertThat(new MarketingConsent(false, false).change(true, null)).isEqualTo(new MarketingConsent(true, false));
        assertThat(new MarketingConsent(true, false).change(null, true)).isEqualTo(new MarketingConsent(true, true));
        assertThatThrownBy(() -> new MarketingConsent(false, false).change(false, true)).isInstanceOf(IllegalArgumentException.class);
        assertThat(MarketingConsent.of(false, true)).isEqualTo(new MarketingConsent(false, false));
    }

    @Test
    @DisplayName("저장 — 바뀐 유형만 이력에 남기고(마케팅 먼저, 서버 약관 버전) 읽은 회원 버전을 올린 뒤 처리 시각을 돌려준다")
    void updateAppendsOnlyChangedTypes() {
        stored(false, false);
        given(ids.generateId()).willReturn(11L, 12L);

        MarketingConsentInfo info = processor.update(MEMBER_ID, new MarketingConsentUpdateCommand(true, true));

        List<MemberAgreement> rows = List.of(
            new MemberAgreement(11L, MEMBER_ID, AgreementType.MARKETING, true, "marketing-v2"),
            new MemberAgreement(12L, MEMBER_ID, AgreementType.MARKETING_NIGHT, true, "marketing-v2"));
        var order = inOrder(members, agreements, events);
        order.verify(members).incrementVersion(MEMBER);
        order.verify(agreements).appendAll(rows);
        // 처리 이벤트는 이력과 같은 행 · 같은 트랜잭션으로 남긴다 (#230 C3a)
        order.verify(events).changed(rows, MarketingConsentSource.CONSENT_SETTINGS);
        assertThat(info).isEqualTo(new MarketingConsentInfo(true, true, true, NOW));
    }

    @Test
    @DisplayName("같은 값이면 이력 · 회원 버전을 건드리지 않고 changed=false · 처리 시각 null 이다(멱등)")
    void sameValueIsIdempotent() {
        stored(true, false);

        assertThat(processor.update(MEMBER_ID, new MarketingConsentUpdateCommand(true, false))).isEqualTo(new MarketingConsentInfo(true, false, false, null));
        verify(members, never()).incrementVersion(any());
        verify(agreements, never()).appendAll(any());
        verify(events, never()).changed(any(), any());
    }

    @Test
    @DisplayName("회원이 없으면 AUTH_003, 동시 저장에서 지면 AUTH_004 이고 이력을 남기지 않는다")
    void refusals() {
        given(members.findById(MEMBER_ID)).willReturn(Optional.empty());
        assertThatThrownBy(() -> processor.update(MEMBER_ID, new MarketingConsentUpdateCommand(true, false)))
            .isInstanceOfSatisfying(MemberException.class, e -> assertThat(e.getErrorCode()).isEqualTo(MemberErrorCode.NOT_FOUND_MEMBER));

        stored(false, false);
        willThrow(new MemberException(MemberErrorCode.MEMBER_UPDATE_CONFLICT)).given(members).incrementVersion(MEMBER);
        assertThatThrownBy(() -> processor.update(MEMBER_ID, new MarketingConsentUpdateCommand(true, false))).isInstanceOf(MemberException.class);
        verify(agreements, never()).appendAll(any());
        verify(events, never()).changed(any(), any());
    }

    @Test
    @DisplayName("기한이 지난 동의에 응답하면 기존 약관 버전으로 재확인 이력만 추가한다")
    void reconfirmAppendsAnExplicitResponseAfterVersionCheck() {
        given(members.findById(MEMBER_ID)).willReturn(Optional.of(MEMBER));
        given(agreements.findLatest(MEMBER_ID, AgreementType.MARKETING))
            .willReturn(Optional.of(new MemberAgreement(1L, MEMBER_ID, AgreementType.MARKETING, true, "v1", CUTOFF.minusSeconds(1), null)));
        given(ids.generateId()).willReturn(11L);

        processor.reconfirm(MEMBER_ID);

        var order = inOrder(members, agreements);
        order.verify(members).incrementVersion(MEMBER);
        order.verify(agreements).appendAll(List.of(new MemberAgreement(11L, MEMBER_ID, AgreementType.MARKETING, true, "v1", null, true)));
        verify(agreements, never()).findLatest(MEMBER_ID, AgreementType.MARKETING_NIGHT);
        verifyNoInteractions(events);
    }

    @Test
    @DisplayName("이력이 없거나 철회했거나 재확인 주기 경계에 있으면 추가하지 않는다")
    void reconfirmDoesNothingWithoutCurrentAndOverdueConsent() {
        given(members.findById(MEMBER_ID)).willReturn(Optional.of(MEMBER));
        given(agreements.findLatest(MEMBER_ID, AgreementType.MARKETING))
            .willReturn(Optional.empty())
            .willReturn(Optional.of(new MemberAgreement(1L, MEMBER_ID, AgreementType.MARKETING, false, "v1", CUTOFF.minusSeconds(1), null)))
            .willReturn(Optional.of(new MemberAgreement(2L, MEMBER_ID, AgreementType.MARKETING, true, "v1", CUTOFF, true)));

        processor.reconfirm(MEMBER_ID);
        processor.reconfirm(MEMBER_ID);
        processor.reconfirm(MEMBER_ID);

        verify(members, never()).incrementVersion(any());
        verify(agreements, never()).appendAll(any());
        verifyNoInteractions(ids, events);
    }

    @Test
    @DisplayName("재확인 전에 실제 활성 고객 계정인지 확인한다")
    void reconfirmRequiresAnActiveCustomer() {
        Member operator = Member.restore(MEMBER_ID, MEMBER.email(), MEMBER.passwordHash(), MEMBER.name(), null, MemberRole.ADMIN, 2L, null);
        Member inactive = Member.restore(MEMBER_ID, MEMBER.email(), MEMBER.passwordHash(), MEMBER.name(), null, MemberRole.CUSTOMER, 2L, NOW);
        given(members.findById(MEMBER_ID)).willReturn(Optional.empty()).willReturn(Optional.of(operator)).willReturn(Optional.of(inactive));

        for (int attempt = 0; attempt < 3; attempt++) {
            assertThatThrownBy(() -> processor.reconfirm(MEMBER_ID))
                .isInstanceOfSatisfying(MemberException.class, e -> assertThat(e.getErrorCode()).isEqualTo(MemberErrorCode.NOT_FOUND_MEMBER));
        }
        verifyNoInteractions(agreements, ids, events);
    }

    @Test
    @DisplayName("재확인이 동시 저장 충돌에서 지면 이력은 추가하지 않는다")
    void reconfirmDoesNotAppendAfterLosingTheVersionCheck() {
        given(members.findById(MEMBER_ID)).willReturn(Optional.of(MEMBER));
        given(agreements.findLatest(MEMBER_ID, AgreementType.MARKETING))
            .willReturn(Optional.of(new MemberAgreement(1L, MEMBER_ID, AgreementType.MARKETING, true, "v1", CUTOFF.minusSeconds(1), null)));
        willThrow(new MemberException(MemberErrorCode.MEMBER_UPDATE_CONFLICT)).given(members).incrementVersion(MEMBER);

        assertThatThrownBy(() -> processor.reconfirm(MEMBER_ID))
            .isInstanceOfSatisfying(MemberException.class, e -> assertThat(e.getErrorCode()).isEqualTo(MemberErrorCode.MEMBER_UPDATE_CONFLICT));
        verify(agreements, never()).appendAll(any());
        verifyNoInteractions(ids, events);
    }
}
