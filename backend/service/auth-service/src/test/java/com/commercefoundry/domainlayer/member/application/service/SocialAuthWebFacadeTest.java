package com.commercefoundry.domainlayer.member.application.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.commercefoundry.domainlayer.member.adapter.in.web.presenter.*;
import com.commercefoundry.domainlayer.member.application.command.SocialLoginCommand;
import com.commercefoundry.domainlayer.member.application.exception.*;
import com.commercefoundry.domainlayer.member.application.info.AuthTokenInfo;
import com.commercefoundry.domainlayer.member.application.service.processor.*;
import com.commercefoundry.domainlayer.member.domain.model.*;
import com.commercefoundry.security.principal.MemberRole;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.TransactionTimedOutException;

class SocialAuthWebFacadeTest {
    private static final Instant STARTED_AT = Instant.parse("2026-01-01T00:00:00Z");
    private final SocialAuthorizationProcessor authorization = mock(SocialAuthorizationProcessor.class);
    private final SocialMemberProcessor members = mock(SocialMemberProcessor.class);
    private final AuthTokenProcessor tokens = mock(AuthTokenProcessor.class);
    private final Clock clock = mock(Clock.class);
    private final SocialAuthWebFacade facade =
        new SocialAuthWebFacade(authorization, members, tokens, new AuthWebPresenter(), new SocialWebPresenter(), clock);
    private final SocialProfile profile = new SocialProfile(SocialProvider.KAKAO, "subject", null, false, null);
    private final SocialLoginCommand command = new SocialLoginCommand("code", "state", "verifier", null);
    private final Member customer = Member.signUp(42, "customer@example.com", "hash", "고객", null);
    /** 재확인이 잠근 행에서 읽어 온 회원. 토큰은 이 회원으로 발급한다. */
    private final Member locked = Member.restore(42, "customer@example.com", "hash", "고객", null, MemberRole.CUSTOMER, 7L);

    @BeforeEach
    void clockMovesAfterFirstReading() {
        when(clock.instant()).thenReturn(STARTED_AT, STARTED_AT.plusSeconds(5));
    }

    @Test
    void existingIdentityIgnoresMissingEmailAndUsesExistingTokenFlow() {
        when(authorization.authenticate("kakao", "code", "state", "verifier")).thenReturn(profile);
        when(members.find(profile)).thenReturn(Optional.of(customer));
        when(members.revalidate(42, profile)).thenReturn(locked);
        when(tokens.issueForLogin(locked, STARTED_AT)).thenReturn(new AuthTokenInfo("access", 60, "refresh", 120));
        assertThat(facade.login("kakao", command).accessToken()).isEqualTo("access");
        // 로그인 시각은 회원 조회 전에 잰다 — 조회 뒤에 끝난 비밀번호 재설정이 이 로그인도 끊게 (#1879). 연결 재확인은 발급 직전이다 (#1894)
        var order = inOrder(authorization, clock, members, tokens);
        order.verify(authorization).authenticate("kakao", "code", "state", "verifier");
        order.verify(clock).instant();
        order.verify(members).find(profile);
        order.verify(members).revalidate(42, profile);
        order.verify(tokens).issueForLogin(locked, STARTED_AT);
        verify(members, never()).hashRandomPassword();
        verify(members, never()).register(any(), any(), any());
    }

    @Test
    void newIdentityRegistersThenIssuesExistingTokenResponse() {
        var agreements = new SignUpAgreements(true, true, false);
        var newCommand = new SocialLoginCommand("code", "state", "verifier", agreements);
        var newProfile = new SocialProfile(SocialProvider.KAKAO, "new-subject", "customer@example.com", true, "고객");
        when(authorization.authenticate("kakao", "code", "state", "verifier")).thenReturn(newProfile);
        when(members.find(newProfile)).thenReturn(Optional.empty());
        when(members.hashRandomPassword()).thenReturn("random-hash");
        when(members.register(newProfile, agreements, "random-hash")).thenReturn(customer);
        when(members.revalidate(42, newProfile)).thenReturn(locked);
        when(tokens.issueForLogin(locked, STARTED_AT)).thenReturn(new AuthTokenInfo("access", 60, "refresh", 120));
        var response = facade.login("kakao", newCommand);
        assertThat(response.accessToken()).isEqualTo("access");
        assertThat(response.refreshToken()).isEqualTo("refresh");
        var order = inOrder(members, tokens);
        order.verify(members).find(newProfile);
        order.verify(members).hashRandomPassword();
        order.verify(members).register(newProfile, agreements, "random-hash");
        order.verify(members).revalidate(42, newProfile);
        order.verify(tokens).issueForLogin(locked, STARTED_AT);
    }

    @Test
    void identityConflictRequeriesAfterFailedRegistration() {
        when(authorization.authenticate("kakao", "code", "state", "verifier")).thenReturn(profile);
        when(members.find(profile)).thenReturn(Optional.empty(), Optional.of(customer));
        when(members.hashRandomPassword()).thenReturn("hash");
        when(members.register(profile, null, "hash")).thenThrow(new MemberException(MemberErrorCode.SOCIAL_IDENTITY_CONFLICT));
        when(members.revalidate(42, profile)).thenReturn(locked);
        when(tokens.issueForLogin(locked, STARTED_AT)).thenReturn(new AuthTokenInfo("access", 60, "refresh", 120));
        facade.login("kakao", command);
        var order = inOrder(members, tokens);
        order.verify(members).find(profile);
        order.verify(members).hashRandomPassword();
        order.verify(members).register(profile, null, "hash");
        order.verify(members).find(profile);
        order.verify(members).revalidate(42, profile);
        order.verify(tokens).issueForLogin(locked, STARTED_AT);
    }

    /** 재설정(#1894)이 연결을 지웠거나 회원 행을 5초 넘게 쥐고 있으면 토큰을 만들지 않고, 인가부터 다시 시작하는 같은 코드로 답한다. */
    @Test
    void unlinkedOrContendedRevalidationNeverIssuesTokens() {
        when(authorization.authenticate("kakao", "code", "state", "verifier")).thenReturn(profile);
        when(members.find(profile)).thenReturn(Optional.of(customer));
        for (RuntimeException failure : List.of(new MemberException(MemberErrorCode.SOCIAL_IDENTITY_CONFLICT), new QueryTimeoutException("query"),
            new TransactionTimedOutException("transaction"), new CannotAcquireLockException("lock"))) {
            doThrow(failure).when(members).revalidate(42, profile);
            assertThatThrownBy(() -> facade.login("kakao", command)).isInstanceOf(MemberException.class)
                .extracting("errorCode").isEqualTo(MemberErrorCode.SOCIAL_IDENTITY_CONFLICT);
        }
        verifyNoInteractions(tokens);
    }

    @Test
    void emailConflictNeverLinksAnotherIdentity() {
        when(authorization.authenticate("kakao", "code", "state", "verifier")).thenReturn(profile);
        when(members.find(profile)).thenReturn(Optional.empty());
        when(members.hashRandomPassword()).thenReturn("hash");
        when(members.register(profile, null, "hash")).thenThrow(new MemberException(MemberErrorCode.DUPLICATE_EMAIL));
        assertThatThrownBy(() -> facade.login("kakao", command)).isInstanceOf(MemberException.class)
            .extracting("errorCode").isEqualTo(MemberErrorCode.DUPLICATE_EMAIL);
        verifyNoInteractions(tokens);
    }
}