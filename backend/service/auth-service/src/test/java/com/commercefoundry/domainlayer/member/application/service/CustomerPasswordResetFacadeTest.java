package com.commercefoundry.domainlayer.member.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.member.adapter.in.web.presenter.CustomerPasswordResetWebPresenter;
import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.info.CustomerPasswordResetInfo;
import com.commercefoundry.domainlayer.member.application.info.CustomerPasswordResetRecipient;
import com.commercefoundry.domainlayer.member.application.service.processor.CustomerPasswordResetAccountProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.CustomerPasswordResetProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.LoginGuardProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.MemberSignUpProcessor;
import com.commercefoundry.domainlayer.member.domain.model.AttemptKind;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetGrant;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.security.principal.MemberRole;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InOrder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.TransactionTimedOutException;

@ExtendWith(OutputCaptureExtension.class)
class CustomerPasswordResetFacadeTest {

    private static final String EMAIL = "customer@example.com";
    private static final String TOKEN = "facade-test-only-token";
    private static final String PASSWORD = "facade-test-password-1";
    private static final Member CUSTOMER = Member.restore(7L, EMAIL, "$2a$10$hash", "홍길동", null, MemberRole.CUSTOMER, 3L);
    private static final CustomerPasswordResetGrant GRANT = CustomerPasswordResetGrant.of(CUSTOMER);
    private static final CustomerPasswordResetRecipient RECIPIENT = new CustomerPasswordResetRecipient(CUSTOMER, List.of());
    private static final CustomerPasswordResetRecipient SOCIAL_ONLY = new CustomerPasswordResetRecipient(
        Member.restore(7L, EMAIL, "$2a$10$hash", "홍길동", null, MemberRole.CUSTOMER, 3L, null, null, false), List.of(SocialProvider.KAKAO));

    private final CustomerPasswordResetProcessor resets = mock(CustomerPasswordResetProcessor.class);
    private final CustomerPasswordResetAccountProcessor accounts = mock(CustomerPasswordResetAccountProcessor.class);
    private final MemberSignUpProcessor signUps = mock(MemberSignUpProcessor.class);
    private final LoginGuardProcessor loginGuard = mock(LoginGuardProcessor.class);
    private final List<Runnable> queued = new ArrayList<>();
    private final CustomerPasswordResetFacade facade = facade(queued::add);

    @Test
    @DisplayName("요청 스레드는 시도 제한과 등록까지만 한다 — 회원 조회 · 발송은 실행기가 돌릴 때 한다")
    void requestThreadDoesNotLookUp() {
        given(accounts.findRecipient(EMAIL)).willReturn(Optional.of(RECIPIENT));

        facade.requestLink(EMAIL, "client");

        verify(resets).admitRequest(EMAIL, "client");
        verify(resets, never()).send(any());
        verify(resets, never()).releaseRequestEmail(any());
        verifyNoInteractions(accounts);
        assertThat(queued).hasSize(1);

        queued.getFirst().run();
        verify(resets).send(CUSTOMER);
        verify(resets, never()).sendSocialLoginNotice(any());
    }

    @Test
    @DisplayName("소셜 전용 계정이면 링크 대신 간편 로그인 안내를 보내고, 로그에는 회원 아이디와 종류만 남는다 (#1894)")
    void socialOnlyGetsNoticeInsteadOfLink(CapturedOutput output) {
        given(accounts.findRecipient(EMAIL)).willReturn(Optional.of(SOCIAL_ONLY));

        facade.requestLink(EMAIL, null);
        queued.getFirst().run();

        verify(resets).sendSocialLoginNotice(SOCIAL_ONLY);
        verify(resets, never()).send(any());
        assertThat(output.getAll()).contains("social login notice: memberId=7").doesNotContain(EMAIL);
    }

    @Test
    @DisplayName("받을 수 없는 이메일이면 메일을 보내지 않는다")
    void noRecipientNoMail() {
        given(accounts.findRecipient(EMAIL)).willReturn(Optional.empty());

        facade.requestLink(EMAIL, null);
        queued.getFirst().run();

        verify(resets, never()).send(any());
    }

    @Test
    @DisplayName("한도 초과 · 기능 꺼짐이면 실행기에 넣지 않는다")
    void rejectedRequestIsNotQueued() {
        willThrow(new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_UNAVAILABLE)).given(resets).admitRequest(any(), any());

        assertThatThrownBy(() -> facade.requestLink(EMAIL, null)).isInstanceOf(MemberException.class);

        assertThat(queued).isEmpty();
        verifyNoInteractions(accounts);
    }

    @Test
    @DisplayName("큐가 차도 같은 성공이다 — 회원을 조회하기 전이라 계정과 무관하고, 센 이메일 1회를 되돌리며, 로그에 이메일이 없다")
    void fullQueueIsSameSuccess(CapturedOutput output) {
        CustomerPasswordResetFacade full = facade(task -> {
            throw new TaskRejectedException("full");
        });

        assertThatCode(() -> full.requestLink(EMAIL, null)).doesNotThrowAnyException();

        verify(resets).releaseRequestEmail(EMAIL);
        verifyNoInteractions(accounts);
        assertThat(output.getAll()).contains("delivery executor rejected it").doesNotContain(EMAIL);
    }

    static Stream<RuntimeException> deliveryFailures() {
        return Stream.of(new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_UNAVAILABLE), new IllegalStateException(EMAIL + " " + TOKEN));
    }

    @ParameterizedTest
    @MethodSource("deliveryFailures")
    @DisplayName("발송 실패는 실행기 밖으로 나가지 않고, 예외 원문 · 이메일을 로그에 남기지 않는다")
    void deliveryFailureIsContained(RuntimeException failure, CapturedOutput output) {
        given(accounts.findRecipient(EMAIL)).willReturn(Optional.of(RECIPIENT));
        willThrow(failure).given(resets).send(CUSTOMER);

        facade.requestLink(EMAIL, null);

        assertThatCode(() -> queued.getFirst().run()).doesNotThrowAnyException();
        assertThat(output.getAll()).contains("customer password reset mail not sent").doesNotContain(EMAIL, TOKEN);
    }

    @Test
    @DisplayName("재설정은 링크 소비 → BCrypt → 저장 · 연결 삭제 · 세션 폐기 → 로그인 창 지우기 순서이고, 실제로 해제한 연결이 있었는지 돌려준다")
    void resetOrder(CapturedOutput output) {
        given(resets.consume(TOKEN, "client")).willReturn(GRANT);
        given(signUps.hashPassword(PASSWORD)).willReturn("$2a$10$new");
        given(accounts.reset(GRANT, "$2a$10$new")).willReturn(new CustomerPasswordResetInfo(CUSTOMER, true), new CustomerPasswordResetInfo(CUSTOMER, false));

        assertThat(facade.reset(TOKEN, PASSWORD, "client").socialAccountsUnlinked()).isTrue();

        InOrder order = inOrder(resets, signUps, accounts, loginGuard);
        order.verify(resets).consume(TOKEN, "client");
        order.verify(signUps).hashPassword(PASSWORD);
        order.verify(accounts).reset(GRANT, "$2a$10$new");
        order.verify(loginGuard).clear(AttemptKind.LOGIN, EMAIL);
        assertThat(facade.reset(TOKEN, PASSWORD, "client").socialAccountsUnlinked()).isFalse();
        assertThat(output.getAll()).contains("customer password reset completed: memberId=7").doesNotContain(EMAIL, TOKEN, PASSWORD, "$2a$10$new");
    }

    @Test
    @DisplayName("링크가 무효면 BCrypt 를 돌리지 않는다")
    void invalidLinkSkipsBcrypt() {
        given(resets.consume(any(), any())).willThrow(new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_INVALID));

        assertThatThrownBy(() -> facade.reset(TOKEN, PASSWORD, null)).isInstanceOf(MemberException.class);

        verifyNoInteractions(signUps, accounts, loginGuard);
    }

    static Stream<RuntimeException> contentions() {
        return Stream.of(new CannotAcquireLockException("lock"), new QueryTimeoutException("query"), new TransactionTimedOutException("transaction"));
    }

    @ParameterizedTest
    @MethodSource("contentions")
    @DisplayName("회원 행 잠금 경합 · 시간 초과는 409 AUTH_069 이고 로그인 창을 지우지 않는다")
    void contentionIsBusy(RuntimeException contention) {
        given(resets.consume(any(), any())).willReturn(GRANT);
        given(signUps.hashPassword(any())).willReturn("$2a$10$new");
        given(accounts.reset(any(), any())).willThrow(contention);

        assertThatThrownBy(() -> facade.reset(TOKEN, PASSWORD, null)).isInstanceOfSatisfying(MemberException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(MemberErrorCode.CUSTOMER_PASSWORD_RESET_BUSY));
        verifyNoInteractions(loginGuard);
    }

    private CustomerPasswordResetFacade facade(TaskExecutor executor) {
        return new CustomerPasswordResetFacade(resets, accounts, signUps, loginGuard, new CustomerPasswordResetWebPresenter(), executor);
    }
}
