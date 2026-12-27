package com.commercefoundry.domainlayer.withdrawal.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.AccessTokenRevocationPort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberWithdrawnEventPort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialIdentityRepositoryPort;
import com.commercefoundry.domainlayer.member.application.service.processor.AuthTokenProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.MemberSessionRevocationProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.MemberWithdrawalProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.MemberWithdrawalReconfirmationProcessor;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.shippingaddress.application.service.processor.ShippingAddressProcessor;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response.WithdrawalResponse;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.presenter.WithdrawalWebPresenter;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalErrorCode;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalException;
import com.commercefoundry.domainlayer.withdrawal.application.service.processor.WithdrawalPreviewProcessor;
import com.commercefoundry.global.properties.WithdrawalProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.hibernate.TransactionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** 탈퇴 실행의 순서와 트랜잭션 경계. 협력 객체와 트랜잭션은 가짜이고, 실제 DB · Redis 는 {@code MemberWithdrawalFlowIntegrationTest} 가 본다. */
class WithdrawalWebFacadeWithdrawTest {

    private static final long MEMBER_ID = 4_611_686_018_427_387_904L;
    private static final Instant ACCESS_ISSUED_AT = Instant.parse("2026-12-26T02:55:00Z");
    private static final Instant WITHDRAWN_AT = Instant.parse("2026-12-26T03:00:00.123456Z");
    private static final String TOKEN_ID = "access-jti";
    private static final String PASSWORD = "fixture-password-1";
    private static final String REFRESH_TOKEN = "fixture-refresh-token";
    private static final Duration WINDOW = Duration.ofMinutes(7);
    private static final WithdrawalProperties ENABLED = new WithdrawalProperties(true, true, WINDOW);

    private final Member confirmed = Member.signUp(MEMBER_ID, "a@example.com", "$2a$10$hash", "홍길동", null);
    /** 재확인과 잠금 사이에 이름이 바뀐 회원 — 확인한 회원과 값이 다르다. */
    private final Member locked = confirmed.changeProfile("새 이름", null);

    private final MemberWithdrawalReconfirmationProcessor reconfirmation = mock(MemberWithdrawalReconfirmationProcessor.class);
    private final MemberWithdrawalProcessor withdrawal = mock(MemberWithdrawalProcessor.class);
    private final ShippingAddressProcessor addresses = mock(ShippingAddressProcessor.class);
    private final WithdrawalPreviewProcessor preview = mock(WithdrawalPreviewProcessor.class);
    private final List<String> steps = new ArrayList<>();
    private final RecordingTransactions transactions = new RecordingTransactions(steps);

    @BeforeEach
    void setUp() {
        given(reconfirmation.reconfirm(anyLong(), any(), any(), any(), any())).willAnswer(call -> step("reconfirm", Optional.of(confirmed)));
        given(preview.isWithdrawable(anyLong())).willAnswer(call -> step("preview", true));
        given(withdrawal.lockForWithdrawal(any(), any())).willAnswer(call -> step("lock", locked));
        doAnswer(call -> step("addresses", null)).when(addresses).deleteAllOf(anyLong());
        given(withdrawal.withdraw(any())).willAnswer(call -> step("withdraw", WITHDRAWN_AT));
        doAnswer(call -> step("end session", null)).when(withdrawal).endCurrentSession(anyLong(), any(), any());
    }

    private <T> T step(String name, T result) {
        steps.add(name);
        return result;
    }

    private WithdrawalWebFacade facade(WithdrawalProperties properties) {
        return new WithdrawalWebFacade(reconfirmation, withdrawal, addresses, preview, new WithdrawalWebPresenter(), properties, transactions);
    }

    private WithdrawalResponse withdraw() {
        return facade(ENABLED).withdraw(MEMBER_ID, ACCESS_ISSUED_AT, TOKEN_ID, PASSWORD, REFRESH_TOKEN);
    }

    @Test
    @DisplayName("재확인 → 주문 판정 → 5초 트랜잭션(잠금 → 배송지 → 탈퇴) → 커밋 → 이 기기 정리 순서이고, 탈퇴 시각을 돌려준다")
    void order() {
        assertThat(withdraw()).isEqualTo(new WithdrawalResponse(WITHDRAWN_AT));

        assertThat(steps).containsExactly("reconfirm", "preview", "begin timeout=5", "lock", "addresses", "withdraw", "commit", "end session");
        verify(reconfirmation).reconfirm(MEMBER_ID, ACCESS_ISSUED_AT, PASSWORD, REFRESH_TOKEN, WINDOW);
        verify(preview).isWithdrawable(MEMBER_ID);
        verify(withdrawal).lockForWithdrawal(confirmed, ACCESS_ISSUED_AT);
        verify(addresses).deleteAllOf(MEMBER_ID);
        verify(withdrawal).endCurrentSession(MEMBER_ID, TOKEN_ID, REFRESH_TOKEN);
    }

    @Test
    @DisplayName("탈퇴에는 재확인한 회원이 아니라 잠근 회원을 넘긴다 — 그 사이 바뀐 버전으로 저장이 충돌하지 않게")
    void withdrawsLockedMember() {
        assertThat(locked).isNotEqualTo(confirmed);

        withdraw();

        verify(withdrawal).withdraw(locked);
        verify(withdrawal, never()).withdraw(confirmed);
    }

    @Test
    @DisplayName("꺼져 있으면 AUTH_071 이고 재확인 · 판정 · 트랜잭션을 하나도 부르지 않는다")
    void disabled() {
        WithdrawalWebFacade disabled = facade(new WithdrawalProperties(false, true, WINDOW));

        assertRejected(() -> disabled.withdraw(MEMBER_ID, ACCESS_ISSUED_AT, TOKEN_ID, PASSWORD, REFRESH_TOKEN), WithdrawalErrorCode.WITHDRAWAL_DISABLED);

        verifyNoInteractions(reconfirmation, withdrawal, addresses, preview);
        assertThat(steps).isEmpty();
    }

    @Test
    @DisplayName("최근 로그인을 증명하지 못하면 AUTH_073 이고 주문을 보지 않는다")
    void recentLoginNotProved() {
        willReturn(Optional.empty()).given(reconfirmation).reconfirm(anyLong(), any(), any(), any(), any());

        assertRejected(this::withdraw, WithdrawalErrorCode.RECENT_LOGIN_REQUIRED);

        verifyNoInteractions(preview, addresses, withdrawal);
        assertThat(steps).isEmpty();
    }

    @Test
    @DisplayName("재확인이 거절하면 그 예외가 그대로 올라가고 주문을 보지 않는다")
    void reconfirmationRejected() {
        MemberException rejected = new MemberException(MemberErrorCode.SOCIAL_REAUTH_FAILED);
        willThrow(rejected).given(reconfirmation).reconfirm(anyLong(), any(), any(), any(), any());

        assertThatThrownBy(this::withdraw).isSameAs(rejected);

        verifyNoInteractions(preview, addresses, withdrawal);
        assertThat(steps).isEmpty();
    }

    @Test
    @DisplayName("막는 사유가 있으면 AUTH_072 이고 트랜잭션을 열지 않는다")
    void blocked() {
        willReturn(false).given(preview).isWithdrawable(anyLong());

        assertRejected(this::withdraw, WithdrawalErrorCode.WITHDRAWAL_BLOCKED);

        verifyNoInteractions(addresses, withdrawal);
        assertThat(steps).containsExactly("reconfirm");
    }

    @Test
    @DisplayName("주문을 관측하지 못하면 AUTH_065 이고 트랜잭션을 열지 않는다")
    void observationUnavailable() {
        willThrow(new WithdrawalException(WithdrawalErrorCode.WITHDRAWAL_CHECK_UNAVAILABLE)).given(preview).isWithdrawable(anyLong());

        assertRejected(this::withdraw, WithdrawalErrorCode.WITHDRAWAL_CHECK_UNAVAILABLE);

        verifyNoInteractions(addresses, withdrawal);
        assertThat(steps).containsExactly("reconfirm");
    }

    static Stream<RuntimeException> lockAndTimeoutFailures() {
        return Stream.of(new QueryTimeoutException("fixture"), new TransactionTimedOutException("fixture"), new PessimisticLockingFailureException("fixture"),
            new CannotAcquireLockException("fixture"), new JpaSystemException(new TransactionException("transaction timeout expired")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("lockAndTimeoutFailures")
    @DisplayName("커밋 전의 잠금 · 시간 초과는 롤백한 뒤 AUTH_074 이고 이 기기를 정리하지 않는다")
    void lockOrTimeoutBeforeCommit(RuntimeException failure) {
        willThrow(failure).given(addresses).deleteAllOf(anyLong());

        assertThatThrownBy(this::withdraw).hasCause(failure)
            .isInstanceOfSatisfying(WithdrawalException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(WithdrawalErrorCode.WITHDRAWAL_BUSY));

        assertThat(steps).containsExactly("reconfirm", "preview", "begin timeout=5", "lock", "rollback");
        verify(withdrawal, never()).endCurrentSession(anyLong(), any(), any());
    }

    static Stream<RuntimeException> commitFailures() {
        return Stream.concat(lockAndTimeoutFailures(),
            Stream.of(new TransactionSystemException("fixture"), new DataAccessResourceFailureException("fixture"), new JpaSystemException(new RuntimeException("fixture"))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("commitFailures")
    @DisplayName("커밋 중의 실패는 이미 탈퇴했을 수 있어 다시 시도(AUTH_074)가 아니라 AUTH_075 다. 이 기기의 로그인도 끊는다")
    void unknownCommitResult(RuntimeException failure) {
        transactions.commitFailure = failure;

        assertThatThrownBy(this::withdraw).hasCause(failure).isInstanceOfSatisfying(WithdrawalException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(WithdrawalErrorCode.WITHDRAWAL_RESULT_UNKNOWN));

        assertThat(steps).endsWith("withdraw", "commit", "end session");
        verify(withdrawal).endCurrentSession(MEMBER_ID, TOKEN_ID, REFRESH_TOKEN);
    }

    @Test
    @DisplayName("잠근 뒤의 다른 실패(겹친 탈퇴 · 저장소 장애 · 묘비 충돌)는 롤백하고 그대로 올린다")
    void otherFailures() {
        for (RuntimeException failure : List.of(new MemberException(MemberErrorCode.NOT_FOUND_MEMBER), new MemberException(MemberErrorCode.TOKEN_STORE_UNAVAILABLE),
            new IllegalStateException("fixture"), new JpaSystemException(new RuntimeException("fixture")))) {
            steps.clear();
            willThrow(failure).given(withdrawal).withdraw(any());

            assertThat(catchThrowable(this::withdraw)).isSameAs(failure);

            assertThat(steps).containsExactly("reconfirm", "preview", "begin timeout=5", "lock", "addresses", "rollback");
        }
        verify(withdrawal, never()).endCurrentSession(anyLong(), any(), any());
    }

    @Test
    @DisplayName("커밋한 뒤 이 기기 정리가 둘 다 실패해도 탈퇴는 성공으로 답한다")
    void sessionCleanupFailureDoesNotFail() {
        AccessTokenRevocationPort accessTokens = mock(AccessTokenRevocationPort.class);
        AuthTokenProcessor tokens = mock(AuthTokenProcessor.class, call -> {
            throw new MemberException(MemberErrorCode.TOKEN_STORE_UNAVAILABLE);
        });
        MemberRepositoryPort members = mock(MemberRepositoryPort.class);
        given(members.findByIdForUpdate(MEMBER_ID)).willReturn(Optional.of(locked));
        given(members.save(any())).willAnswer(call -> call.getArgument(0));
        willThrow(new MemberException(MemberErrorCode.TOKEN_STORE_UNAVAILABLE)).given(accessTokens).revoke(TOKEN_ID);
        MemberWithdrawalProcessor real = new MemberWithdrawalProcessor(members, mock(SocialIdentityRepositoryPort.class), mock(MemberWithdrawnEventPort.class),
            mock(MemberSessionRevocationProcessor.class), tokens, accessTokens, Clock.fixed(WITHDRAWN_AT, ZoneOffset.UTC));
        WithdrawalWebFacade facade = new WithdrawalWebFacade(reconfirmation, real, addresses, preview, new WithdrawalWebPresenter(), ENABLED, transactions);

        assertThat(facade.withdraw(MEMBER_ID, ACCESS_ISSUED_AT, TOKEN_ID, PASSWORD, REFRESH_TOKEN)).isEqualTo(new WithdrawalResponse(WITHDRAWN_AT));

        assertThat(steps).endsWith("commit");
        verify(accessTokens).revoke(TOKEN_ID);
        assertThat(mockingDetails(tokens).getInvocations()).as("access 차단이 실패해도 refresh 정리를 시도한다").hasSize(1);
    }

    @Test
    @DisplayName("Facade 는 바깥 트랜잭션에 합류하지 않는다 — 원격 호출과 BCrypt 가 커넥션을 쥐지 않게")
    void suspendsOuterTransaction() throws NoSuchMethodException {
        Transactional boundary = WithdrawalWebFacade.class.getMethod("withdraw", long.class, Instant.class, String.class, String.class, String.class)
            .getAnnotation(Transactional.class);

        assertThat(boundary.propagation()).isEqualTo(Propagation.NOT_SUPPORTED);
    }

    private static void assertRejected(ThrowingCallable call, WithdrawalErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(WithdrawalException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
    }

    /** 시작 · 커밋 · 롤백을 협력 객체 호출과 한 줄에 적는다. */
    private static final class RecordingTransactions implements PlatformTransactionManager {

        private final List<String> steps;
        private RuntimeException commitFailure;

        private RecordingTransactions(List<String> steps) {
            this.steps = steps;
        }

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            steps.add("begin timeout=" + definition.getTimeout());
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
            steps.add("commit");
            if (commitFailure != null) {
                throw commitFailure;
            }
        }

        @Override
        public void rollback(TransactionStatus status) {
            steps.add("rollback");
        }
    }
}
