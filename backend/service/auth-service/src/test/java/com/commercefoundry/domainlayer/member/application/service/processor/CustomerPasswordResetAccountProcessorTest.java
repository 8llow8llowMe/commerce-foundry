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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.info.CustomerPasswordResetInfo;
import com.commercefoundry.domainlayer.member.application.info.CustomerPasswordResetRecipient;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.RefreshTokenStorePort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialIdentityRepositoryPort;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetGrant;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenRotationPolicy;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InOrder;
import org.springframework.dao.QueryTimeoutException;

class CustomerPasswordResetAccountProcessorTest {

    private static final String EMAIL = "customer@example.com";
    private static final Member CUSTOMER = Member.restore(7L, EMAIL, "$2a$10$old", "홍길동", null, MemberRole.CUSTOMER, 3L);
    private static final Member SOCIAL_ONLY = Member.restore(7L, EMAIL, "$2a$10$old", "홍길동", null, MemberRole.CUSTOMER, 3L, null, null, false);
    private static final CustomerPasswordResetGrant GRANT = CustomerPasswordResetGrant.of(CUSTOMER);
    private static final RefreshTokenRotationPolicy POLICY = new RefreshTokenRotationPolicy(Duration.ofSeconds(30), 3, Duration.ofDays(14), Duration.ofDays(30));

    private final MemberRepositoryPort members = mock(MemberRepositoryPort.class);
    private final SocialIdentityRepositoryPort identities = mock(SocialIdentityRepositoryPort.class);
    private final RefreshTokenStorePort refreshTokens = mock(RefreshTokenStorePort.class);
    private final CustomerPasswordResetAccountProcessor processor =
        new CustomerPasswordResetAccountProcessor(members, identities, new MemberSessionRevocationProcessor(refreshTokens, POLICY, TestTokens.FIXED_CLOCK));

    static Stream<Member> ineligible() {
        return Stream.of(
            Member.restore(7L, EMAIL, "$2a$10$old", "운영자", null, MemberRole.ADMIN, 3L),
            Member.restore(7L, EMAIL, "$2a$10$old", "운영자", null, MemberRole.STAFF, 3L),
            Member.restore(7L, EMAIL, "$2a$10$old", "탈퇴", null, MemberRole.CUSTOMER, 3L, null, Instant.EPOCH)
        );
    }

    @Test
    @DisplayName("답할 대상은 정규화한 이메일로 찾은 활성 고객이다. 일반 계정이면 소셜 연결을 조회하지 않는다")
    void findsActiveCustomer() {
        given(members.findByEmail(EMAIL)).willReturn(Optional.of(CUSTOMER));

        assertThat(processor.findRecipient("  Customer@Example.com ")).contains(new CustomerPasswordResetRecipient(CUSTOMER, List.of()));
        verifyNoInteractions(identities);
    }

    @Test
    @DisplayName("소셜 전용 계정은 가입한 제공자와 함께 돌려주고, 쓸 때는 링크가 맞아도 AUTH_066 이다 (#1894)")
    void socialOnlyIsAnsweredButCannotReset() {
        given(members.findByEmail(EMAIL)).willReturn(Optional.of(SOCIAL_ONLY));
        given(members.findByIdForUpdate(7L)).willReturn(Optional.of(SOCIAL_ONLY));
        given(identities.findProviders(7L)).willReturn(List.of(SocialProvider.KAKAO));

        assertThat(GRANT.matches(SOCIAL_ONLY)).isTrue();
        assertThat(processor.findRecipient(EMAIL)).contains(new CustomerPasswordResetRecipient(SOCIAL_ONLY, List.of(SocialProvider.KAKAO)));
        assertInvalid();
        verify(members, never()).save(any());
        verify(identities, never()).deleteAllByMemberId(anyLong());
        verifyNoInteractions(refreshTokens);
    }

    @ParameterizedTest
    @MethodSource("ineligible")
    @DisplayName("운영자 · 탈퇴 회원은 링크를 받지 못하고, 쓸 때 다시 검사해도 AUTH_066 이다")
    void ineligibleMembersAreRejectedTwice(Member member) {
        given(members.findByEmail(EMAIL)).willReturn(Optional.of(member));
        given(members.findByIdForUpdate(7L)).willReturn(Optional.of(member));

        assertThat(processor.findRecipient(EMAIL)).isEmpty();
        assertInvalid();
        verify(members, never()).save(any());
        verifyNoInteractions(refreshTokens, identities);
    }

    @Test
    @DisplayName("링크를 만든 뒤 비밀번호가 바뀌었거나(버전이 같아도) 회원이 없으면 AUTH_066 이다")
    void changedPasswordOrMissingMember() {
        given(members.findByIdForUpdate(7L)).willReturn(
            Optional.of(Member.restore(7L, EMAIL, "$2a$10$other", "홍길동", null, MemberRole.CUSTOMER, 3L)), Optional.empty());

        assertInvalid();
        assertInvalid();
        verify(members, never()).save(any());
        verifyNoInteractions(refreshTokens);
    }

    @Test
    @DisplayName("링크를 만든 뒤 이름 · 전화만 바뀌었으면(버전 증가) 링크는 그대로 쓸 수 있다 — 세션을 쥔 사람이 프로필 변경으로 재설정을 막지 못한다")
    void profileChangeKeepsLink() {
        Member renamed = Member.restore(7L, EMAIL, "$2a$10$old", "다른 이름", "01000000000", MemberRole.CUSTOMER, 9L);
        given(members.findByIdForUpdate(7L)).willReturn(Optional.of(renamed));
        given(members.save(any())).willAnswer(call -> call.getArgument(0));

        assertThat(processor.reset(GRANT, "$2a$10$new")).isEqualTo(new CustomerPasswordResetInfo(renamed.changePassword("$2a$10$new"), false));
    }

    @Test
    @DisplayName("기다리는 잠금으로 회원 행을 읽는다 — 로그인 잠금과 겹쳐도 소비한 링크를 바로 잃지 않는다")
    void waitsForRowLock() {
        given(members.findByIdForUpdate(7L)).willReturn(Optional.of(CUSTOMER));
        given(members.save(any())).willAnswer(call -> call.getArgument(0));

        processor.reset(GRANT, "$2a$10$new");

        verify(members).findByIdForUpdate(7L);
        verify(members, never()).findByIdForSecurityUpdate(anyLong());
    }

    @Test
    @DisplayName("비밀번호 저장 → 소셜 연결 삭제 → 지금 시각으로 refresh 전체 폐기 순서다 — 기준은 절대 수명 + 시계 오차만큼 남기고, 끼어든 회전까지 덮게 두 번 쓴다")
    void savesThenUnlinksThenRevokesSessions() {
        Member saved = Member.restore(7L, EMAIL, "$2a$10$new", "홍길동", null, MemberRole.CUSTOMER, 4L);
        given(members.findByIdForUpdate(7L)).willReturn(Optional.of(CUSTOMER));
        given(members.save(CUSTOMER.changePassword("$2a$10$new"))).willReturn(saved);
        given(identities.deleteAllByMemberId(7L)).willReturn(2);

        assertThat(processor.reset(GRANT, "$2a$10$new")).isEqualTo(new CustomerPasswordResetInfo(saved, true));

        InOrder order = inOrder(members, identities, refreshTokens);
        order.verify(members).findByIdForUpdate(7L);
        order.verify(members).save(CUSTOMER.changePassword("$2a$10$new"));
        order.verify(identities).deleteAllByMemberId(7L);
        order.verify(refreshTokens, times(2)).revokeMemberFamilies(7L, TestTokens.NOW, Duration.ofDays(30).plusSeconds(60));
    }

    @Test
    @DisplayName("소셜 연결 삭제가 실패하면 예외를 그대로 올리고 세션을 폐기하지 않는다 — 트랜잭션이 비밀번호를 롤백하고 Redis 는 그대로다 (#1894)")
    void unlinkFailureLeavesSessions() {
        given(members.findByIdForUpdate(7L)).willReturn(Optional.of(CUSTOMER));
        given(members.save(any())).willAnswer(call -> call.getArgument(0));
        given(identities.deleteAllByMemberId(7L)).willThrow(new QueryTimeoutException("delete"));

        assertThatThrownBy(() -> processor.reset(GRANT, "$2a$10$new")).isInstanceOf(QueryTimeoutException.class);
        verifyNoInteractions(refreshTokens);
    }

    @Test
    @DisplayName("세션 폐기가 실패하면 예외를 그대로 올린다 — 트랜잭션이 비밀번호를 롤백한다")
    void revocationFailurePropagates() {
        given(members.findByIdForUpdate(7L)).willReturn(Optional.of(CUSTOMER));
        given(members.save(any())).willAnswer(call -> call.getArgument(0));
        willThrow(new MemberException(MemberErrorCode.TOKEN_STORE_UNAVAILABLE)).given(refreshTokens).revokeMemberFamilies(anyLong(), any(), any());

        assertThatThrownBy(() -> processor.reset(GRANT, "$2a$10$new")).isInstanceOfSatisfying(MemberException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(MemberErrorCode.TOKEN_STORE_UNAVAILABLE));
    }

    private void assertInvalid() {
        assertThatThrownBy(() -> processor.reset(GRANT, "$2a$10$new")).isInstanceOfSatisfying(MemberException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(MemberErrorCode.CUSTOMER_PASSWORD_RESET_INVALID));
    }
}
