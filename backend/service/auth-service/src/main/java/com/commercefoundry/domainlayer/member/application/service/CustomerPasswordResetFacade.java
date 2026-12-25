package com.commercefoundry.domainlayer.member.application.service;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.CustomerPasswordResetResponse;
import com.commercefoundry.domainlayer.member.adapter.in.web.presenter.CustomerPasswordResetWebPresenter;
import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.info.CustomerPasswordResetInfo;
import com.commercefoundry.domainlayer.member.application.info.CustomerPasswordResetRecipient;
import com.commercefoundry.domainlayer.member.application.port.in.CustomerPasswordResetWebUseCase;
import com.commercefoundry.domainlayer.member.application.service.processor.CustomerPasswordResetAccountProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.CustomerPasswordResetProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.LoginGuardProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.MemberSignUpProcessor;
import com.commercefoundry.domainlayer.member.domain.model.AttemptKind;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetGrant;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionTimedOutException;

/**
 * 고객 비밀번호 재설정 (#1879). 트랜잭션을 여기에 걸지 않는다 — Redis · SMTP · BCrypt 는 트랜잭션 밖이고, 잠금 · 저장 · 소셜 연결 삭제 · 필수 세션 폐기만 Processor 트랜잭션이다.
 *
 * <p>로그에는 회원 아이디 · 오류 코드 · 예외 타입만 남긴다. 이메일 · 토큰 · 메일 예외 원문은 남기지 않는다.
 */
@Slf4j
@Service
public class CustomerPasswordResetFacade implements CustomerPasswordResetWebUseCase {

    private final CustomerPasswordResetProcessor customerPasswordResetProcessor;
    private final CustomerPasswordResetAccountProcessor customerPasswordResetAccountProcessor;
    private final MemberSignUpProcessor memberSignUpProcessor;
    private final LoginGuardProcessor loginGuardProcessor;
    private final CustomerPasswordResetWebPresenter customerPasswordResetWebPresenter;
    private final TaskExecutor deliveryExecutor;

    public CustomerPasswordResetFacade(
        CustomerPasswordResetProcessor customerPasswordResetProcessor, CustomerPasswordResetAccountProcessor customerPasswordResetAccountProcessor,
        MemberSignUpProcessor memberSignUpProcessor, LoginGuardProcessor loginGuardProcessor, CustomerPasswordResetWebPresenter customerPasswordResetWebPresenter,
        @Qualifier("customerPasswordResetExecutor") TaskExecutor deliveryExecutor
    ) {
        this.customerPasswordResetProcessor = customerPasswordResetProcessor;
        this.customerPasswordResetAccountProcessor = customerPasswordResetAccountProcessor;
        this.memberSignUpProcessor = memberSignUpProcessor;
        this.loginGuardProcessor = loginGuardProcessor;
        this.customerPasswordResetWebPresenter = customerPasswordResetWebPresenter;
        this.deliveryExecutor = deliveryExecutor;
    }

    /**
     * 요청 스레드는 시도 제한과 실행기 등록까지만 한다. 회원 조회부터 전용 실행기에서 해 응답 내용 · 시간이 가입 여부 · 계정 종류 · 발송 결과에 따라 달라지지 않는다.
     * 큐가 차면 버린다 — 등록은 조회 전이라 이것도 계정과 무관하고, 응답은 같다. 메일이 나가지 않았으므로 센 이메일 한도는 되돌린다.
     */
    @Override
    public void requestLink(String email, String clientSubject) {
        customerPasswordResetProcessor.admitRequest(email, clientSubject);
        try {
            deliveryExecutor.execute(() -> deliver(email));
        } catch (TaskRejectedException rejected) {
            log.warn("customer password reset request dropped: delivery executor rejected it");
            customerPasswordResetProcessor.releaseRequestEmail(email);
        }
    }

    /** 전용 실행기에서 돈다. 예외를 밖으로 던지지 않는다 — 스레드의 기본 처리기가 원문을 출력하지 않게. */
    private void deliver(String email) {
        try {
            customerPasswordResetAccountProcessor.findRecipient(email).ifPresent(this::send);
        } catch (MemberException failure) {
            log.warn("customer password reset mail not sent: code={}", failure.getErrorCode().getCode());
        } catch (RuntimeException failure) {
            log.warn("customer password reset mail not sent: {}", failure.getClass().getName());
        }
    }

    private void send(CustomerPasswordResetRecipient recipient) {
        Member customer = recipient.customer();
        if (customer.isSocialOnly()) {
            customerPasswordResetProcessor.sendSocialLoginNotice(recipient);
            log.info("customer password reset answered with social login notice: memberId={}", customer.id());
            return;
        }
        customerPasswordResetProcessor.send(customer);
        log.info("customer password reset link sent: memberId={}", customer.id());
    }

    /** 링크 소비 → BCrypt → 잠금 · 저장 · 소셜 연결 삭제 · 세션 폐기 순서다. 소비한 링크는 뒤 단계가 실패해도 되살리지 않는다 — 새 링크로 다시 시작한다. */
    @Override
    public CustomerPasswordResetResponse reset(String token, String newPassword, String clientSubject) {
        CustomerPasswordResetGrant grant = customerPasswordResetProcessor.consume(token, clientSubject);
        String passwordHash = memberSignUpProcessor.hashPassword(newPassword);
        CustomerPasswordResetInfo reset;
        try {
            reset = customerPasswordResetAccountProcessor.reset(grant, passwordHash);
        } catch (QueryTimeoutException | TransactionTimedOutException | PessimisticLockingFailureException contention) {
            throw new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_BUSY, contention);
        }
        log.info("customer password reset completed: memberId={}, socialAccountsUnlinked={}", reset.customer().id(), reset.socialAccountsUnlinked());
        // 비밀번호를 여러 번 틀린 뒤 재설정한 고객이 새 비밀번호로도 429 를 받지 않게 로그인 창을 지운다. 메일함 주인임을 확인한 뒤다. 실패해도 응답은 그대로다
        loginGuardProcessor.clear(AttemptKind.LOGIN, reset.customer().email());
        return customerPasswordResetWebPresenter.toResponse(reset);
    }
}
