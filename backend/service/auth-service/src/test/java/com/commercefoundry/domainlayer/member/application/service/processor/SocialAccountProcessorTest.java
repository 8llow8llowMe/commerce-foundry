package com.commercefoundry.domainlayer.member.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.info.SocialAccountDisconnectionInfo;
import com.commercefoundry.domainlayer.member.application.info.SocialAccountsInfo;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialIdentityRepositoryPort;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.principal.MemberRole;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 소셜 연결 해제(#1895)의 확인 순서. 실제 잠금 · 롤백은 {@code SocialAccountIntegrationTest} 와 {@code SocialOnlyAccountPersistenceTest} 가 본다. */
class SocialAccountProcessorTest {

    private static final Instant ISSUED_AT = Instant.parse("2026-01-01T00:00:00Z");
    private static final Member AUTHENTICATED = Member.restore(7L, "customer@example.com", "$2a$10$hash", "홍길동", null, MemberRole.CUSTOMER, 3L);

    private final MemberRepositoryPort members = mock(MemberRepositoryPort.class);
    private final SocialIdentityRepositoryPort identities = mock(SocialIdentityRepositoryPort.class);
    private final MemberSessionRevocationProcessor revocation = mock(MemberSessionRevocationProcessor.class);
    private final SocialAccountProcessor processor = new SocialAccountProcessor(members, identities, mock(SnowflakeIdGenerator.class), revocation);

    @Test
    @DisplayName("회원 행 잠금 → 폐기 시각 재확인 → 삭제 → 남은 연결 조회 → 세션 폐기 순서다. 폐기 뒤에는 질의하지 않는다")
    void revokesSessionsLast() {
        givenLocked(AUTHENTICATED);
        given(identities.deleteByMemberIdAndProvider(7L, SocialProvider.KAKAO)).willReturn(1);
        given(identities.findProviders(7L)).willReturn(List.of(SocialProvider.NAVER));

        assertThat(disconnect()).isEqualTo(new SocialAccountDisconnectionInfo(new SocialAccountsInfo(true, List.of(SocialProvider.NAVER)), true));

        var order = inOrder(members, identities, revocation);
        order.verify(members).findByIdForUpdate(7L);
        order.verify(revocation).requireIssuedAfterRevocation(7L, ISSUED_AT);
        order.verify(identities).deleteByMemberIdAndProvider(7L, SocialProvider.KAKAO);
        order.verify(identities).findProviders(7L);
        order.verify(revocation).revokeAll(7L);
        verifyNoMoreInteractions(members, identities, revocation);
    }

    @Test
    @DisplayName("지운 연결이 없으면 성공으로 답하되 세션을 폐기하지 않는다")
    void notConnectedProviderKeepsSessions() {
        givenLocked(AUTHENTICATED);
        given(identities.findProviders(7L)).willReturn(List.of(SocialProvider.NAVER));

        assertThat(disconnect()).isEqualTo(new SocialAccountDisconnectionInfo(new SocialAccountsInfo(true, List.of(SocialProvider.NAVER)), false));

        verify(revocation, never()).revokeAll(anyLong());
    }

    @Test
    @DisplayName("잠근 회원이 없거나 고객이 아니거나 탈퇴했으면 AUTH_003, 소셜 전용이면 AUTH_070 이다. 삭제도 폐기도 하지 않는다")
    void ineligibleMembersAreRejected() {
        given(members.findByIdForUpdate(7L)).willReturn(Optional.empty());
        assertRejected(this::disconnect, MemberErrorCode.NOT_FOUND_MEMBER);
        givenLocked(Member.restore(7L, "customer@example.com", "$2a$10$hash", "운영자", null, MemberRole.ADMIN, 3L));
        assertRejected(this::disconnect, MemberErrorCode.NOT_FOUND_MEMBER);
        givenLocked(Member.restore(7L, "customer@example.com", "$2a$10$hash", "탈퇴", null, MemberRole.CUSTOMER, 3L, null, Instant.EPOCH));
        assertRejected(this::disconnect, MemberErrorCode.NOT_FOUND_MEMBER);
        givenLocked(Member.restore(7L, "customer@example.com", "$2a$10$hash", "홍길동", null, MemberRole.CUSTOMER, 3L, null, null, false));
        assertRejected(this::disconnect, MemberErrorCode.SOCIAL_ONLY_ACCOUNT);
        verifyNoInteractions(identities, revocation);
    }

    @Test
    @DisplayName("잠근 뒤 읽은 폐기 시각에 걸리면 AUTH_011 이다 — 재설정이 비밀번호까지 바꿨어도 비밀번호 불일치로 답하지 않는다")
    void revokedAccessWinsOverChangedPassword() {
        givenLocked(AUTHENTICATED.changePassword("$2a$10$changed"));
        willThrow(new MemberException(MemberErrorCode.REFRESH_TOKEN_INVALID)).given(revocation).requireIssuedAfterRevocation(7L, ISSUED_AT);

        assertRejected(this::disconnect, MemberErrorCode.REFRESH_TOKEN_INVALID);

        verifyNoInteractions(identities);
        verify(revocation, never()).revokeAll(anyLong());
    }

    @Test
    @DisplayName("재인증한 뒤 비밀번호가 바뀌었으면 AUTH_058 이다. 이름만 바뀐 회원은 통과한다")
    void passwordChangedAfterReauthentication() {
        givenLocked(AUTHENTICATED.changePassword("$2a$10$changed"));
        assertRejected(this::disconnect, MemberErrorCode.SOCIAL_REAUTH_FAILED);
        verifyNoInteractions(identities);
        verify(revocation, never()).revokeAll(anyLong());

        givenLocked(AUTHENTICATED.changeProfile("김철수", null));
        assertThat(disconnect().sessionsRevoked()).isFalse();
    }

    @Test
    @DisplayName("삭제가 실패하면 예외를 그대로 올리고 세션을 폐기하지 않는다")
    void deleteFailureLeavesSessions() {
        givenLocked(AUTHENTICATED);
        given(identities.deleteByMemberIdAndProvider(anyLong(), any())).willThrow(new IllegalStateException("delete"));

        assertThatThrownBy(this::disconnect).isInstanceOf(IllegalStateException.class);

        verify(revocation, never()).revokeAll(anyLong());
    }

    private void givenLocked(Member member) {
        given(members.findByIdForUpdate(7L)).willReturn(Optional.of(member));
    }

    private SocialAccountDisconnectionInfo disconnect() {
        return processor.disconnect(AUTHENTICATED, ISSUED_AT, SocialProvider.KAKAO);
    }

    private static void assertRejected(ThrowingCallable call, MemberErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(MemberException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo(code));
    }
}
