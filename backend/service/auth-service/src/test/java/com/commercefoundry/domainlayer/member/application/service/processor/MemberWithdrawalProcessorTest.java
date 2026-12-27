package com.commercefoundry.domainlayer.member.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.AccessTokenRevocationPort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberWithdrawnEventPort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialIdentityRepositoryPort;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.security.principal.MemberRole;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(MockitoExtension.class)
class MemberWithdrawalProcessorTest {

    private static final long MEMBER_ID = 7L;
    private static final Instant AT = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant NOW = Instant.parse("2026-12-26T03:00:00.123456789Z");
    private static final Instant ISSUED_AT = Instant.parse("2026-12-26T02:59:00Z");
    private static final String JTI = "3f2b8f2e-6a0e-4a52-9a43-2f7f8a3b1c11";

    @Mock
    private MemberRepositoryPort memberRepositoryPort;

    @Mock
    private SocialIdentityRepositoryPort socialIdentityRepositoryPort;

    @Mock
    private MemberWithdrawnEventPort memberWithdrawnEventPort;

    @Mock
    private MemberSessionRevocationProcessor memberSessionRevocationProcessor;

    @Mock
    private AuthTokenProcessor authTokenProcessor;

    @Mock
    private AccessTokenRevocationPort accessTokenRevocationPort;

    private MemberWithdrawalProcessor processor;

    @BeforeEach
    void setUp() {
        processor = new MemberWithdrawalProcessor(memberRepositoryPort, socialIdentityRepositoryPort, memberWithdrawnEventPort, memberSessionRevocationProcessor,
            authTokenProcessor, accessTokenRevocationPort, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    @DisplayName("활성 고객이면 연결된 제공자를 중복 없이 제공자 선언 순서로 준다")
    void activeCustomer() {
        given(memberRepositoryPort.findById(MEMBER_ID)).willReturn(Optional.of(Member.signUp(MEMBER_ID, "a@example.com", "$2a$10$hash", "홍길동", null)));
        given(socialIdentityRepositoryPort.findProviders(MEMBER_ID)).willReturn(List.of(SocialProvider.NAVER, SocialProvider.KAKAO));

        assertThat(processor.getActiveCustomerSocialProviders(MEMBER_ID)).containsExactly(SocialProvider.KAKAO, SocialProvider.NAVER);
    }

    @Test
    @DisplayName("회원이 없으면 AUTH_003 이고 제공자를 읽지 않는다")
    void missing() {
        given(memberRepositoryPort.findById(MEMBER_ID)).willReturn(Optional.empty());

        assertNotFound();
    }

    @Test
    @DisplayName("탈퇴한 고객은 AUTH_003 이다")
    void withdrawn() {
        given(memberRepositoryPort.findById(MEMBER_ID)).willReturn(Optional.of(
            Member.restore(MEMBER_ID, "withdrawn@example.invalid", "invalid", "탈퇴 회원", null, MemberRole.CUSTOMER, 1L, null, AT)));

        assertNotFound();
    }

    @Test
    @DisplayName("운영자 계정은 AUTH_003 이다 — 고객 탈퇴 대상이 아니다")
    void operator() {
        given(memberRepositoryPort.findById(MEMBER_ID)).willReturn(Optional.of(Member.admin(MEMBER_ID, "admin@example.com", "$2a$10$hash", "관리자")));

        assertNotFound();
    }

    @Nested
    @DisplayName("회원 행을 잠근 뒤 다시 보기 (#884)")
    class LockForWithdrawal {

        @Test
        @DisplayName("바뀐 것이 없으면 잠근 최신 회원을 돌려준다 — 이름 · 버전만 바뀐 것은 막지 않는다")
        void unchanged() {
            Member locked = customer("$2a$10$hash", true, 5L);
            given(memberRepositoryPort.findByIdForUpdate(MEMBER_ID)).willReturn(Optional.of(locked));

            assertThat(processor.lockForWithdrawal(customer("$2a$10$hash", true, 4L), ISSUED_AT)).isSameAs(locked);
            verify(memberSessionRevocationProcessor).requireIssuedAfterRevocation(MEMBER_ID, ISSUED_AT);
        }

        @Test
        @DisplayName("없는 회원 · 겹친 탈퇴가 먼저 끝난 회원 · 운영자는 AUTH_003 이고 폐기 시각을 읽지 않는다")
        void notActiveCustomer() {
            Member confirmed = customer("$2a$10$hash", true, 4L);
            given(memberRepositoryPort.findByIdForUpdate(MEMBER_ID)).willReturn(
                Optional.empty(), Optional.of(confirmed.withdraw(AT)), Optional.of(Member.admin(MEMBER_ID, "admin@example.com", "$2a$10$hash", "관리자")));

            for (int i = 0; i < 3; i++) {
                assertRejected(confirmed, MemberErrorCode.NOT_FOUND_MEMBER);
            }
            verifyNoInteractions(memberSessionRevocationProcessor);
        }

        @Test
        @DisplayName("소셜 전용으로 확인했는데 그사이 재설정으로 비밀번호 계정이 됐으면 AUTH_004 다 — 다시 확인해야 한다")
        void accountKindChanged() {
            given(memberRepositoryPort.findByIdForUpdate(MEMBER_ID)).willReturn(Optional.of(customer("$2a$10$next", true, 5L)));

            assertRejected(customer("$2a$10$hash", false, 4L), MemberErrorCode.MEMBER_UPDATE_CONFLICT);
        }

        @Test
        @DisplayName("재설정과 겹쳤으면 비밀번호가 바뀌었어도 AUTH_011 이다 — 폐기 시각을 해시보다 먼저 본다")
        void revokedBeforeHash() {
            given(memberRepositoryPort.findByIdForUpdate(MEMBER_ID)).willReturn(Optional.of(customer("$2a$10$next", true, 5L)));
            willThrow(new MemberException(MemberErrorCode.REFRESH_TOKEN_INVALID)).given(memberSessionRevocationProcessor).requireIssuedAfterRevocation(MEMBER_ID, ISSUED_AT);

            assertRejected(customer("$2a$10$hash", true, 4L), MemberErrorCode.REFRESH_TOKEN_INVALID);
        }

        @Test
        @DisplayName("확인한 비밀번호가 그사이 바뀌었으면 AUTH_058 이다")
        void passwordChanged() {
            given(memberRepositoryPort.findByIdForUpdate(MEMBER_ID)).willReturn(Optional.of(customer("$2a$10$next", true, 5L)));

            assertRejected(customer("$2a$10$hash", true, 4L), MemberErrorCode.SOCIAL_REAUTH_FAILED);
        }

        private void assertRejected(Member confirmed, MemberErrorCode code) {
            assertThatThrownBy(() -> processor.lockForWithdrawal(confirmed, ISSUED_AT))
                .isInstanceOfSatisfying(MemberException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
        }
    }

    @Nested
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("탈퇴 (#884)")
    class Withdraw {

        private final Member locked = customer("$2a$10$hash", true, 5L);

        @Test
        @DisplayName("회원 저장 → 이벤트 → 연결 삭제 → 폐기 순서이고 폐기가 마지막이다. 시각은 마이크로초로 맞춰 행 · 이벤트 · 반환이 같다")
        void order() {
            Instant withdrawnAt = Instant.parse("2026-12-26T03:00:00.123456Z");
            given(memberRepositoryPort.save(any())).willAnswer(invocation -> invocation.getArgument(0));

            assertThat(processor.withdraw(locked)).isEqualTo(withdrawnAt);

            InOrder order = inOrder(memberRepositoryPort, memberWithdrawnEventPort, socialIdentityRepositoryPort, memberSessionRevocationProcessor,
                authTokenProcessor, accessTokenRevocationPort);
            order.verify(memberRepositoryPort).save(locked.withdraw(withdrawnAt));
            order.verify(memberWithdrawnEventPort).withdrawn(MEMBER_ID, withdrawnAt);
            order.verify(socialIdentityRepositoryPort).deleteAllByMemberId(MEMBER_ID);
            order.verify(memberSessionRevocationProcessor).revokeAll(MEMBER_ID);
            order.verifyNoMoreInteractions();
        }

        @Test
        @DisplayName("이메일 묘비값이 이미 있으면 이메일 중복(AUTH_002)이 아니라 500 이 될 예외이고, 로그에는 회원 아이디만 남는다")
        void tombstoneCollision(CapturedOutput output) {
            RuntimeException violation = new RuntimeException("uk_member_email");
            given(memberRepositoryPort.save(any())).willThrow(new MemberException(MemberErrorCode.DUPLICATE_EMAIL, violation));

            assertThatThrownBy(() -> processor.withdraw(locked)).isInstanceOf(IllegalStateException.class).hasCause(violation)
                .hasMessageNotContaining("@");
            assertThat(output.getAll()).contains("ERROR", "memberId=" + MEMBER_ID).doesNotContain(locked.email(), "@withdrawn.invalid", locked.name());
            verifyNoInteractions(memberWithdrawnEventPort, socialIdentityRepositoryPort, memberSessionRevocationProcessor);
        }

        @Test
        @DisplayName("다른 저장 거절(버전 충돌)은 그대로 올린다")
        void otherSaveFailure() {
            given(memberRepositoryPort.save(any())).willThrow(new MemberException(MemberErrorCode.MEMBER_UPDATE_CONFLICT));

            assertThatThrownBy(() -> processor.withdraw(locked))
                .isInstanceOfSatisfying(MemberException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.MEMBER_UPDATE_CONFLICT));
        }
    }

    @Nested
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("커밋 뒤 지금 세션 정리 (#884)")
    class EndCurrentSession {

        @Test
        @DisplayName("access 를 먼저 차단하고 이 기기의 refresh family 를 지운다")
        void endsSession() {
            processor.endCurrentSession(MEMBER_ID, JTI, "refresh-token");

            InOrder order = inOrder(accessTokenRevocationPort, authTokenProcessor);
            order.verify(accessTokenRevocationPort).revoke(JTI);
            order.verify(authTokenProcessor).revokeOwnFamily(MEMBER_ID, "refresh-token");
        }

        @Test
        @DisplayName("둘 다 실패해도 던지지 않고 각각 시도하며, warn 에 아이디 · jti 만 남긴다")
        void bestEffort(CapturedOutput output) {
            willThrow(new MemberException(MemberErrorCode.TOKEN_STORE_UNAVAILABLE)).given(accessTokenRevocationPort).revoke(JTI);
            willThrow(new MemberException(MemberErrorCode.TOKEN_STORE_UNAVAILABLE)).given(authTokenProcessor).revokeOwnFamily(MEMBER_ID, "refresh-token");

            assertThatCode(() -> processor.endCurrentSession(MEMBER_ID, JTI, "refresh-token")).doesNotThrowAnyException();

            verify(authTokenProcessor).revokeOwnFamily(MEMBER_ID, "refresh-token");
            assertThat(output.getAll()).contains("WARN", "step=access token revocation, memberId=7, jti=" + JTI, "step=refresh family revocation")
                .doesNotContain("refresh-token");
        }
    }

    private static Member customer(String hash, boolean passwordEnabled, long version) {
        return Member.restore(MEMBER_ID, "a@example.com", hash, "홍길동", "01012345678", MemberRole.CUSTOMER, version, null, null, passwordEnabled);
    }

    private void assertNotFound() {
        assertThatThrownBy(() -> processor.getActiveCustomerSocialProviders(MEMBER_ID))
            .isInstanceOfSatisfying(MemberException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.NOT_FOUND_MEMBER));
        verifyNoInteractions(socialIdentityRepositoryPort);
    }
}
