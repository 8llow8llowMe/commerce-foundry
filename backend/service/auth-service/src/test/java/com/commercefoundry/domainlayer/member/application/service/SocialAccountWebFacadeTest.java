package com.commercefoundry.domainlayer.member.application.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SocialAccountDisconnectionResponse;
import com.commercefoundry.domainlayer.member.adapter.in.web.presenter.*;
import com.commercefoundry.domainlayer.member.application.exception.*;
import com.commercefoundry.domainlayer.member.application.info.SocialAccountDisconnectionInfo;
import com.commercefoundry.domainlayer.member.application.info.SocialAccountsInfo;
import com.commercefoundry.domainlayer.member.application.port.out.SocialProviderPort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialStateStorePort;
import com.commercefoundry.domainlayer.member.application.service.processor.*;
import com.commercefoundry.domainlayer.member.domain.model.*;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.TransactionTimedOutException;

class SocialAccountWebFacadeTest {
    private static final Instant ISSUED_AT = Instant.parse("2026-01-01T00:00:00Z");
    private static final Member MEMBER = Member.signUp(10, "customer@example.com", "hash", "Customer", null);

    private final MemberSessionRevocationProcessor revocation = mock(MemberSessionRevocationProcessor.class);
    private final SocialAccountReauthenticationProcessor reauthentication = mock(SocialAccountReauthenticationProcessor.class);
    private final SocialAuthorizationProcessor authorization = mock(SocialAuthorizationProcessor.class);
    private final SocialAccountProcessor accounts = mock(SocialAccountProcessor.class);
    private final SocialAccountWebFacade facade = new SocialAccountWebFacade(revocation, reauthentication, authorization, accounts,
        new SocialAccountWebPresenter(), new SocialWebPresenter());

    /** 비밀번호 재설정 전 토큰(#1879). 재인증 · state 소비 · provider 호출 전에 거절해 재발급한 토큰으로 같은 state 를 쓸 수 있다. */
    @Test
    void revokedAccessTokenStopsBeforeReauthenticationAndStateConsumption() {
        for (MemberErrorCode code : java.util.List.of(MemberErrorCode.REFRESH_TOKEN_INVALID, MemberErrorCode.TOKEN_STORE_UNAVAILABLE)) {
            doThrow(new MemberException(code)).when(revocation).requireIssuedAfterRevocation(10, ISSUED_AT);
            assertThatThrownBy(() -> facade.authorize(10, ISSUED_AT, "kakao", "password")).isInstanceOf(MemberException.class)
                .extracting("errorCode").isEqualTo(code);
            assertThatThrownBy(() -> facade.link(10, ISSUED_AT, "kakao", "code", "state", "verifier")).isInstanceOf(MemberException.class)
                .extracting("errorCode").isEqualTo(code);
            assertThatThrownBy(() -> facade.disconnect(10, ISSUED_AT, "kakao", "password")).isInstanceOf(MemberException.class)
                .extracting("errorCode").isEqualTo(code);
        }
        verifyNoInteractions(reauthentication, authorization, accounts);
    }

    @Test
    void lockTimeoutAndDeadlockBecomeRetryableConflictOutsideProcessorTransaction() {
        var profile = new SocialProfile(SocialProvider.KAKAO, "subject", null, false, null);
        when(authorization.authenticateLink(10, "kakao", "code", "state", "verifier")).thenReturn(profile);
        for (RuntimeException failure : java.util.List.of(new QueryTimeoutException("timeout"), new TransactionTimedOutException("timeout"),
            new PessimisticLockingFailureException("lock"))) {
            doThrow(failure).when(accounts).link(10, ISSUED_AT, profile);
            assertThatThrownBy(() -> facade.link(10, ISSUED_AT, "kakao", "code", "state", "verifier")).isInstanceOf(MemberException.class)
                .extracting("errorCode").isEqualTo(MemberErrorCode.MEMBER_UPDATE_CONFLICT);
        }
    }

    /** 연결 해제(#1895). 모르는 제공자는 시도 횟수를 쓰지 않고, 재인증이 실패하면 회원 행을 잠그지 않는다. */
    @Test
    void disconnectResolvesProviderBeforeCountingAndStopsWhenReauthenticationFails() {
        when(authorization.resolve("google")).thenThrow(new MemberException(MemberErrorCode.SOCIAL_PROVIDER_UNSUPPORTED));
        assertThatThrownBy(() -> facade.disconnect(10, ISSUED_AT, "google", "password")).isInstanceOf(MemberException.class)
            .extracting("errorCode").isEqualTo(MemberErrorCode.SOCIAL_PROVIDER_UNSUPPORTED);
        verifyNoInteractions(reauthentication);

        when(authorization.resolve("kakao")).thenReturn(SocialProvider.KAKAO);
        for (MemberErrorCode code : java.util.List.of(MemberErrorCode.SOCIAL_REAUTH_FAILED, MemberErrorCode.SOCIAL_REAUTH_LIMITED,
            MemberErrorCode.SOCIAL_REAUTH_UNAVAILABLE, MemberErrorCode.SOCIAL_ONLY_ACCOUNT)) {
            doThrow(new MemberException(code)).when(reauthentication).authenticate(10, "password");
            assertThatThrownBy(() -> facade.disconnect(10, ISSUED_AT, "kakao", "password")).isInstanceOf(MemberException.class)
                .extracting("errorCode").isEqualTo(code);
        }
        verifyNoInteractions(accounts);
    }

    @Test
    void disconnectReturnsRemainingProvidersAndTranslatesLockFailures() {
        when(authorization.resolve("kakao")).thenReturn(SocialProvider.KAKAO);
        when(reauthentication.authenticate(10, "password")).thenReturn(MEMBER);
        when(accounts.disconnect(MEMBER, ISSUED_AT, SocialProvider.KAKAO))
            .thenReturn(new SocialAccountDisconnectionInfo(new SocialAccountsInfo(true, java.util.List.of(SocialProvider.NAVER)), true))
            .thenThrow(new QueryTimeoutException("timeout"), new TransactionTimedOutException("timeout"), new PessimisticLockingFailureException("lock"));

        assertThat(facade.disconnect(10, ISSUED_AT, "kakao", "password"))
            .isEqualTo(new SocialAccountDisconnectionResponse(true, java.util.List.of("naver"), true));
        var order = inOrder(revocation, authorization, reauthentication, accounts);
        order.verify(revocation).requireIssuedAfterRevocation(10, ISSUED_AT);
        order.verify(authorization).resolve("kakao");
        order.verify(reauthentication).authenticate(10, "password");
        order.verify(accounts).disconnect(MEMBER, ISSUED_AT, SocialProvider.KAKAO);
        for (int failure = 0; failure < 3; failure++) {
            assertThatThrownBy(() -> facade.disconnect(10, ISSUED_AT, "kakao", "password")).isInstanceOf(MemberException.class)
                .extracting("errorCode").isEqualTo(MemberErrorCode.MEMBER_UPDATE_CONFLICT);
        }
    }

    /** 소셜 로그인 기능을 꺼도 해제할 수 있다 — 제공자 이름만 해석하고 기능이 켜졌는지 · state 저장소는 보지 않는다. */
    @Test
    void disconnectWorksWhileSocialLoginIsDisabled() {
        var provider = mock(SocialProviderPort.class);
        var states = mock(SocialStateStorePort.class);
        doThrow(new MemberException(MemberErrorCode.SOCIAL_DISABLED)).when(provider).requireEnabled(any());
        var disabled = new SocialAccountWebFacade(revocation, reauthentication, new SocialAuthorizationProcessor(provider, states, null), accounts,
            new SocialAccountWebPresenter(), new SocialWebPresenter());
        when(reauthentication.authenticate(10, "password")).thenReturn(MEMBER);
        when(accounts.disconnect(MEMBER, ISSUED_AT, SocialProvider.NAVER))
            .thenReturn(new SocialAccountDisconnectionInfo(new SocialAccountsInfo(true, java.util.List.of()), false));

        assertThat(disabled.disconnect(10, ISSUED_AT, "naver", "password"))
            .isEqualTo(new SocialAccountDisconnectionResponse(true, java.util.List.of(), false));
        assertThatThrownBy(() -> disabled.disconnect(10, ISSUED_AT, "google", "password")).isInstanceOf(MemberException.class)
            .extracting("errorCode").isEqualTo(MemberErrorCode.SOCIAL_PROVIDER_UNSUPPORTED);
        verifyNoInteractions(provider, states);
    }
}
