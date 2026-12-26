package com.commercefoundry;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SocialAccountDisconnectionResponse;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SocialAccountsResponse;
import com.commercefoundry.domainlayer.member.application.command.SocialLoginCommand;
import com.commercefoundry.domainlayer.member.application.exception.*;
import com.commercefoundry.domainlayer.member.application.port.out.*;
import com.commercefoundry.domainlayer.member.application.service.SocialAccountWebFacade;
import com.commercefoundry.domainlayer.member.application.service.SocialAuthWebFacade;
import com.commercefoundry.domainlayer.member.application.service.processor.*;
import com.commercefoundry.domainlayer.member.adapter.out.persistence.repository.MemberRepository;
import com.commercefoundry.domainlayer.member.adapter.out.persistence.repository.MemberAgreementRepository;
import com.commercefoundry.domainlayer.member.domain.model.*;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest
@ActiveProfiles("test")
class SocialAccountIntegrationTest {
    private static final Instant ISSUED_AT = Instant.parse("2026-01-01T00:00:00Z");

    @Autowired SocialAccountProcessor accounts;
    @Autowired SocialAccountWebFacade facade;
    @Autowired SocialAuthWebFacade socialLogin;
    @Autowired MemberLoginProcessor passwordLogin;
    @Autowired MemberRepositoryPort members;
    @Autowired MemberRepository memberRows;
    @Autowired MemberAgreementRepository agreements;
    @Autowired CustomerPasswordResetAccountProcessor passwordResets;
    @MockitoSpyBean SocialIdentityRepositoryPort identities;
    @Autowired PasswordEncoder encoder;
    @MockitoBean SocialProviderPort provider;
    @MockitoBean SocialStateStorePort states;
    @MockitoBean LoginAttemptCounterPort attempts;
    @MockitoBean RefreshTokenStorePort refresh;

    @Test
    void linkFreshProofRetryThenPasswordAndSocialLoginKeepSameMemberWithoutChangingProfileOrAgreements() {
        Member member = customer();
        long memberCount = memberRows.count();
        long agreementCount = agreements.count();
        String state = "s".repeat(43), verifier = "v".repeat(43);
        String freshState = "f".repeat(43);
        SocialProfile profile = profile(unique());
        when(attempts.record(eq(AttemptKind.LOGIN), eq(member.email()), any())).thenReturn(new LoginAttemptOutcome(1, Duration.ofMinutes(15)));
        when(states.saveLink(anyString(), eq(member.id()), eq(SocialProvider.KAKAO), anyString(), any())).thenReturn(true);
        when(provider.authorizeUrl(eq(SocialProvider.KAKAO), anyString())).thenReturn("https://example.com");
        assertThat(facade.authorize(member.id(), ISSUED_AT, "kakao", "password123").state()).hasSize(43);
        when(states.consumeLink(anyString(), eq(member.id()), eq(SocialProvider.KAKAO), anyString())).thenReturn(true, true, false);
        when(provider.authenticate(SocialProvider.KAKAO, "code", state)).thenReturn(profile);
        when(provider.authenticate(SocialProvider.KAKAO, "fresh-code", freshState)).thenReturn(profile);
        assertThat(facade.link(member.id(), ISSUED_AT, "kakao", "fresh-code", freshState, verifier).providers()).containsExactly("kakao");
        assertThat(facade.link(member.id(), ISSUED_AT, "kakao", "code", state, verifier).providers()).containsExactly("kakao");
        assertThatThrownBy(() -> facade.link(member.id(), ISSUED_AT, "kakao", "code", state, verifier)).isInstanceOf(MemberException.class)
            .extracting("errorCode").isEqualTo(MemberErrorCode.SOCIAL_STATE_INVALID);
        verify(refresh, atLeastOnce()).findMemberRevokedAt(member.id());
        verifyNoMoreInteractions(refresh);
        when(states.consume(anyString(), eq(SocialProvider.KAKAO), anyString())).thenReturn(true);
        socialLogin.login("kakao", new SocialLoginCommand("code", state, verifier, null));
        verify(refresh).saveNewFamily(anyString(), eq(member.id()), anyString(), any(), any());
        assertThat(passwordLogin.authenticate(passwordLogin.findByEmail(member.email()), "password123").id()).isEqualTo(member.id());
        assertThat(members.findById(member.id())).contains(member);
        assertThat(memberRows.count()).isEqualTo(memberCount);
        assertThat(agreements.count()).isEqualTo(agreementCount);
        assertThat(identities.findProviders(member.id())).containsExactly(SocialProvider.KAKAO);
    }

    /** 완료 도중에 끝난 비밀번호 재설정(#1879) — state 를 소비하기 전에는 통과했어도 회원 행을 잠근 뒤의 확인이 거절하고 연결을 남기지 않는다. */
    @Test
    void resetFinishedDuringLinkIsCaughtAfterRowLock() {
        Member member = customer();
        when(states.consumeLink(anyString(), eq(member.id()), eq(SocialProvider.KAKAO), anyString())).thenReturn(true);
        when(provider.authenticate(SocialProvider.KAKAO, "code", "s".repeat(43))).thenReturn(profile(unique()));
        when(refresh.findMemberRevokedAt(member.id())).thenReturn(Optional.empty(), Optional.of(ISSUED_AT.plusMillis(1)));
        assertThatThrownBy(() -> facade.link(member.id(), ISSUED_AT, "kakao", "code", "s".repeat(43), "v".repeat(43))).isInstanceOf(MemberException.class)
            .extracting("errorCode").isEqualTo(MemberErrorCode.REFRESH_TOKEN_INVALID);
        verify(provider).authenticate(SocialProvider.KAKAO, "code", "s".repeat(43));
        assertThat(identities.findProviders(member.id())).isEmpty();
    }

    @Test
    void wrongPasswordAndOtherMemberProofNeverReachProvider() {
        Member member = customer();
        when(attempts.record(eq(AttemptKind.LOGIN), eq(member.email()), any())).thenReturn(new LoginAttemptOutcome(1, Duration.ofMinutes(15)));
        assertThatThrownBy(() -> facade.authorize(member.id(), ISSUED_AT, "kakao", "wrong")).isInstanceOf(MemberException.class)
            .extracting("errorCode").isEqualTo(MemberErrorCode.SOCIAL_REAUTH_FAILED);
        assertThatThrownBy(() -> facade.link(member.id(), ISSUED_AT, "kakao", "code", "s".repeat(43), "v".repeat(43))).isInstanceOf(MemberException.class)
            .extracting("errorCode").isEqualTo(MemberErrorCode.SOCIAL_STATE_INVALID);
        verify(provider, never()).authenticate(any(), any(), any());
        assertThat(identities.findProviders(member.id())).isEmpty();
    }

    @Test
    void sameMemberConcurrentSamePairIsIdempotentAndDifferentSubjectConflicts() throws Exception {
        Member member = customer();
        SocialProfile profile = profile(unique());
        assertThat(race(member.id(), profile, member.id(), profile)).containsExactlyInAnyOrder(true, true);
        assertThat(identities.findProviders(member.id())).containsExactly(SocialProvider.KAKAO);
        assertThatThrownBy(() -> accounts.link(member.id(), ISSUED_AT, profile(unique()))).satisfies(this::assertConflict);
    }

    @Test
    void crossMemberConcurrentSubjectAndSameMemberConcurrentProviderHaveSingleWinner() throws Exception {
        Member first = customer(), second = customer();
        SocialProfile profile = profile(unique());
        assertThat(race(first.id(), profile, second.id(), profile)).containsExactlyInAnyOrder(true, false);
        assertThat(identities.findMemberId(profile.provider(), profile.subject()).orElseThrow()).isIn(first.id(), second.id());
        Member third = customer();
        assertThat(race(third.id(), profile(unique()), third.id(), profile(unique()))).containsExactlyInAnyOrder(true, false);
        assertThat(identities.findProviders(third.id())).containsExactly(SocialProvider.KAKAO);
    }

    /** 연결 삭제가 실패하면(#1894) 이미 내보낸 비밀번호 변경 · 삭제가 함께 되돌아가고 세션 폐기는 시작하지 않는다. */
    @Test
    void unlinkFailureDuringPasswordResetRollsBackPasswordAndIdentities() {
        Member member = customer();
        accounts.link(member.id(), ISSUED_AT, profile(unique()));
        clearInvocations(refresh);
        doAnswer(call -> {
            assertThat((int) call.callRealMethod()).isEqualTo(1);
            throw new QueryTimeoutException("delete");
        }).when(identities).deleteAllByMemberId(member.id());

        assertThatThrownBy(() -> passwordResets.reset(CustomerPasswordResetGrant.of(member), encoder.encode("next-password-1"))).isInstanceOf(QueryTimeoutException.class);

        assertThat(members.findById(member.id())).contains(member);
        assertThat(identities.findProviders(member.id())).containsExactly(SocialProvider.KAKAO);
        assertThat(passwordLogin.authenticate(passwordLogin.findByEmail(member.email()), "password123").id()).isEqualTo(member.id());
        verifyNoInteractions(refresh);
    }

    /** 소셜 전용 계정(#1894)은 시작에서 계수 · 비교 전에, 완료에서 잠근 행으로 다시 거절된다. 가입한 소셜은 그대로다. */
    @Test
    void socialOnlyAccountCannotStartOrCompleteLink() {
        String subject = unique();
        Member member = socialOnly(subject);
        assertThatThrownBy(() -> facade.authorize(member.id(), ISSUED_AT, "naver", "password123")).isInstanceOf(MemberException.class)
            .extracting("errorCode").isEqualTo(MemberErrorCode.SOCIAL_ONLY_ACCOUNT);
        verifyNoInteractions(attempts, states);

        when(states.consumeLink(anyString(), eq(member.id()), any(), anyString())).thenReturn(true);
        when(provider.authenticate(any(), eq("code"), anyString())).thenReturn(
            new SocialProfile(SocialProvider.NAVER, unique(), null, false, null), profile(subject));
        for (String name : List.of("naver", "kakao")) {
            assertThatThrownBy(() -> facade.link(member.id(), ISSUED_AT, name, "code", "s".repeat(43), "v".repeat(43))).isInstanceOf(MemberException.class)
                .extracting("errorCode").isEqualTo(MemberErrorCode.SOCIAL_ONLY_ACCOUNT);
        }
        assertThat(identities.findSubject(member.id(), SocialProvider.KAKAO)).contains(subject);
        assertThat(identities.findProviders(member.id())).containsExactly(SocialProvider.KAKAO);
    }

    @Test
    void listTellsWhetherAccountUsesPassword() {
        Member customer = customer();
        assertThat(facade.list(customer.id())).isEqualTo(new SocialAccountsResponse(true, List.of()));
        accounts.link(customer.id(), ISSUED_AT, profile(unique()));
        assertThat(facade.list(customer.id())).isEqualTo(new SocialAccountsResponse(true, List.of("kakao")));
        assertThat(facade.list(socialOnly(unique()).id())).isEqualTo(new SocialAccountsResponse(false, List.of("kakao")));
    }

    /** 연결 해제(#1895). 그 제공자만 지우고 모든 세션을 폐기한다. 그 소셜은 원래 회원으로 로그인하지 못하고 새 가입 절차로 가며, 같은 제공자의 다른 계정을 연결할 수 있다. */
    @Test
    void disconnectRemovesOnlyThatProviderAndAllowsAnotherAccountOfIt() {
        Member member = customer();
        SocialProfile former = profile(unique()), naver = new SocialProfile(SocialProvider.NAVER, unique(), null, false, null);
        accounts.link(member.id(), ISSUED_AT, former);
        accounts.link(member.id(), ISSUED_AT, naver);
        allowAttempts(member);

        assertThat(facade.disconnect(member.id(), ISSUED_AT, "kakao", "password123")).isEqualTo(new SocialAccountDisconnectionResponse(true, List.of("naver"), true));

        verify(attempts).reset(AttemptKind.LOGIN, member.email());
        verify(refresh, times(2)).revokeMemberFamilies(eq(member.id()), any(), any());
        assertThat(identities.findMemberId(former.provider(), former.subject())).isEmpty();
        when(states.consume(anyString(), eq(SocialProvider.KAKAO), anyString())).thenReturn(true);
        when(provider.authenticate(SocialProvider.KAKAO, "code", "s".repeat(43))).thenReturn(former);
        assertThatThrownBy(() -> socialLogin.login("kakao", new SocialLoginCommand("code", "s".repeat(43), "v".repeat(43), null))).isInstanceOf(MemberException.class)
            .extracting("errorCode").isEqualTo(MemberErrorCode.SOCIAL_AGREEMENTS_REQUIRED);
        verify(refresh, never()).saveNewFamily(anyString(), anyLong(), anyString(), any(), any());

        String another = unique();
        assertThat(accounts.link(member.id(), ISSUED_AT, profile(another)).providers()).containsExactly(SocialProvider.KAKAO, SocialProvider.NAVER);
        assertThat(identities.findSubject(member.id(), SocialProvider.KAKAO)).contains(another);
        assertThat(members.findById(member.id())).contains(member);
    }

    @Test
    void disconnectWithWrongOrOverLimitPasswordKeepsIdentityAndSessions() {
        Member member = customer();
        accounts.link(member.id(), ISSUED_AT, profile(unique()));
        when(attempts.record(eq(AttemptKind.LOGIN), eq(member.email()), any()))
            .thenReturn(new LoginAttemptOutcome(1, Duration.ofMinutes(15)), new LoginAttemptOutcome(1_000, Duration.ofMinutes(15)));

        assertDisconnectRejected(member, "wrong", MemberErrorCode.SOCIAL_REAUTH_FAILED);
        assertDisconnectRejected(member, "password123", MemberErrorCode.SOCIAL_REAUTH_LIMITED);

        verify(attempts, never()).reset(any(), anyString());
    }

    /** 자리값 해시와 맞는 비밀번호를 보내도 비교 · 계수 전에 거절한다. 유일한 로그인 수단은 그대로다. */
    @Test
    void socialOnlyAccountCannotDisconnectItsOnlyLogin() {
        assertDisconnectRejected(socialOnly(unique()), "password123", MemberErrorCode.SOCIAL_ONLY_ACCOUNT);
        verifyNoInteractions(attempts);
    }

    /** 재인증한 뒤 회원 행을 잠그기 전에 끝난 비밀번호 변경 · 세션 폐기는 잠근 뒤의 재확인이 잡는다. */
    @Test
    void changesBetweenReauthenticationAndRowLockAreCaught() {
        Member revoked = customer();
        accounts.link(revoked.id(), ISSUED_AT, profile(unique()));
        allowAttempts(revoked);
        when(refresh.findMemberRevokedAt(revoked.id())).thenReturn(Optional.empty(), Optional.of(ISSUED_AT));
        assertDisconnectRejected(revoked, "password123", MemberErrorCode.REFRESH_TOKEN_INVALID);

        Member changed = customer();
        accounts.link(changed.id(), ISSUED_AT, profile(unique()));
        allowAttempts(changed);
        doAnswer(call -> members.save(changed.changePassword(encoder.encode("next-password-1")))).when(attempts).reset(AttemptKind.LOGIN, changed.email());
        assertDisconnectRejected(changed, "password123", MemberErrorCode.SOCIAL_REAUTH_FAILED);
    }

    /** 폐기의 첫 쓰기든 둘째 쓰기든 실패하면 이미 내보낸 삭제를 되돌린다 — 연결만 지워지고 세션이 남은 성공을 만들지 않는다. */
    @Test
    void revocationFailureRollsBackDisconnection() {
        Member member = customer();
        accounts.link(member.id(), ISSUED_AT, profile(unique()));
        allowAttempts(member);
        doThrow(new MemberException(MemberErrorCode.TOKEN_STORE_UNAVAILABLE)).doNothing().doThrow(new MemberException(MemberErrorCode.TOKEN_STORE_UNAVAILABLE))
            .when(refresh).revokeMemberFamilies(eq(member.id()), any(), any());

        for (int writes : new int[]{1, 3}) {
            assertThatThrownBy(() -> facade.disconnect(member.id(), ISSUED_AT, "kakao", "password123")).isInstanceOf(MemberException.class)
                .extracting("errorCode").isEqualTo(MemberErrorCode.TOKEN_STORE_UNAVAILABLE);
            verify(refresh, times(writes)).revokeMemberFamilies(eq(member.id()), any(), any());
            assertThat(identities.findProviders(member.id())).containsExactly(SocialProvider.KAKAO);
        }
        verify(identities, times(2)).deleteByMemberIdAndProvider(member.id(), SocialProvider.KAKAO);
    }

    @Test
    void disconnectingUnlinkedProviderSucceedsWithoutRevokingSessions() {
        Member member = customer();
        accounts.link(member.id(), ISSUED_AT, profile(unique()));
        allowAttempts(member);

        assertThat(facade.disconnect(member.id(), ISSUED_AT, "naver", "password123")).isEqualTo(new SocialAccountDisconnectionResponse(true, List.of("kakao"), false));

        verify(refresh, never()).revokeMemberFamilies(anyLong(), any(), any());
    }

    private void allowAttempts(Member member) {
        when(attempts.record(eq(AttemptKind.LOGIN), eq(member.email()), any())).thenReturn(new LoginAttemptOutcome(1, Duration.ofMinutes(15)));
    }

    private void assertDisconnectRejected(Member member, String password, MemberErrorCode code) {
        assertThatThrownBy(() -> facade.disconnect(member.id(), ISSUED_AT, "kakao", password)).isInstanceOf(MemberException.class)
            .extracting("errorCode").isEqualTo(code);
        assertThat(identities.findProviders(member.id())).containsExactly(SocialProvider.KAKAO);
        verify(refresh, never()).revokeMemberFamilies(eq(member.id()), any(), any());
    }

    private List<Boolean> race(long firstId, SocialProfile first, long secondId, SocialProfile second) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<Boolean> one = pool.submit(() -> after(start, firstId, first));
            Future<Boolean> two = pool.submit(() -> after(start, secondId, second));
            start.countDown();
            return List.of(one.get(10, TimeUnit.SECONDS), two.get(10, TimeUnit.SECONDS));
        }
    }

    private boolean after(CountDownLatch start, long id, SocialProfile profile) throws Exception {
        start.await();
        try { accounts.link(id, ISSUED_AT, profile); return true; }
        catch (RuntimeException conflict) { assertConflict(conflict); return false; }
    }

    private void assertConflict(Throwable conflict) {
        if (conflict instanceof MemberException member) {
            assertThat(member.getErrorCode()).isEqualTo(MemberErrorCode.SOCIAL_IDENTITY_CONFLICT);
            return;
        }
        // Production constraint-name translation is verified against PostgreSQL in SocialIdentityPersistenceTest.
        assertThat(conflict).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        Throwable cause = ((org.springframework.dao.DataIntegrityViolationException) conflict).getMostSpecificCause();
        assertThat(cause).isInstanceOf(java.sql.SQLException.class);
        assertThat(((java.sql.SQLException) cause).getSQLState()).isEqualTo("23505");
        assertThat(cause.getMessage().toLowerCase(java.util.Locale.ROOT)).contains("uk_social_identity_");
    }

    private Member customer() {
        return members.save(Member.signUp(System.nanoTime(), unique() + "@example.com", encoder.encode("password123"), "Customer", null));
    }

    private Member socialOnly(String subject) {
        Member member = members.save(Member.socialSignUp(System.nanoTime(), unique() + "@example.com", encoder.encode("password123"), "Customer"));
        identities.append(System.nanoTime(), member.id(), SocialProvider.KAKAO, subject);
        return member;
    }

    private SocialProfile profile(String subject) {
        return new SocialProfile(SocialProvider.KAKAO, subject, "ignored@example.com", false, "Ignored");
    }

    private String unique() { return UUID.randomUUID().toString(); }
}
