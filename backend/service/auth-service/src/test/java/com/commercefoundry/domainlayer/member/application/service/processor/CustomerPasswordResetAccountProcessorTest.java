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
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.RefreshTokenStorePort;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetGrant;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenRotationPolicy;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InOrder;

class CustomerPasswordResetAccountProcessorTest {

    private static final String EMAIL = "customer@example.com";
    private static final Member CUSTOMER = Member.restore(7L, EMAIL, "$2a$10$old", "홍길동", null, MemberRole.CUSTOMER, 3L);
    private static final CustomerPasswordResetGrant GRANT = CustomerPasswordResetGrant.of(CUSTOMER);
    private static final RefreshTokenRotationPolicy POLICY = new RefreshTokenRotationPolicy(Duration.ofSeconds(30), 3, Duration.ofDays(14), Duration.ofDays(30));

    private final MemberRepositoryPort members = mock(MemberRepositoryPort.class);
    private final RefreshTokenStorePort refreshTokens = mock(RefreshTokenStorePort.class);
    private final CustomerPasswordResetAccountProcessor processor =
        new CustomerPasswordResetAccountProcessor(members, new MemberSessionRevocationProcessor(refreshTokens, POLICY, TestTokens.FIXED_CLOCK));

    static Stream<Member> ineligible() {
        return Stream.of(
            Member.restore(7L, EMAIL, "$2a$10$old", "운영자", null, MemberRole.ADMIN, 3L),
            Member.restore(7L, EMAIL, "$2a$10$old", "운영자", null, MemberRole.STAFF, 3L),
            Member.restore(7L, EMAIL, "$2a$10$old", "탈퇴", null, MemberRole.CUSTOMER, 3L, null, Instant.EPOCH)
        );
    }

    @Test
    @DisplayName("링크 대상은 정규화한 이메일로 찾은 활성 고객이다")
    void findsActiveCustomer() {
        given(members.findByEmail(EMAIL)).willReturn(Optional.of(CUSTOMER));

        assertThat(processor.findRecipient("  Customer@Example.com ")).contains(CUSTOMER);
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
        verifyNoInteractions(refreshTokens);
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

        assertThat(processor.reset(GRANT, "$2a$10$new")).isEqualTo(renamed.changePassword("$2a$10$new"));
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
    @DisplayName("비밀번호를 저장한 뒤 지금 시각으로 그 고객의 refresh 를 모두 폐기한다 — 기준은 절대 수명 + 시계 오차만큼 남기고, 끼어든 회전까지 덮게 두 번 쓴다")
    void savesThenRevokesSessions() {
        Member saved = Member.restore(7L, EMAIL, "$2a$10$new", "홍길동", null, MemberRole.CUSTOMER, 4L);
        given(members.findByIdForUpdate(7L)).willReturn(Optional.of(CUSTOMER));
        given(members.save(CUSTOMER.changePassword("$2a$10$new"))).willReturn(saved);

        assertThat(processor.reset(GRANT, "$2a$10$new")).isEqualTo(saved);

        InOrder order = inOrder(members, refreshTokens);
        order.verify(members).save(CUSTOMER.changePassword("$2a$10$new"));
        order.verify(refreshTokens, times(2)).revokeMemberFamilies(7L, TestTokens.NOW, Duration.ofDays(30).plusSeconds(60));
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
