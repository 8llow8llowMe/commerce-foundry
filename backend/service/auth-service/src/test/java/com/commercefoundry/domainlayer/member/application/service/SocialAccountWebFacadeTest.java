package com.commercefoundry.domainlayer.member.application.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.commercefoundry.domainlayer.member.adapter.in.web.presenter.*;
import com.commercefoundry.domainlayer.member.application.exception.*;
import com.commercefoundry.domainlayer.member.application.service.processor.*;
import com.commercefoundry.domainlayer.member.domain.model.*;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.TransactionTimedOutException;

class SocialAccountWebFacadeTest {
    private static final Instant ISSUED_AT = Instant.parse("2026-01-01T00:00:00Z");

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
}
