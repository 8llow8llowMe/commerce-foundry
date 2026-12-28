package com.commercefoundry.domainlayer.withdrawal.application.service;

import com.commercefoundry.domainlayer.member.application.service.processor.MemberWithdrawalProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.MemberWithdrawalReconfirmationProcessor;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.domainlayer.shippingaddress.application.service.processor.ShippingAddressProcessor;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response.WithdrawalPreviewResponse;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response.WithdrawalResponse;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.presenter.WithdrawalWebPresenter;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalErrorCode;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalException;
import com.commercefoundry.domainlayer.withdrawal.application.port.in.WithdrawalWebUseCase;
import com.commercefoundry.domainlayer.withdrawal.application.service.processor.WithdrawalPreviewProcessor;
import com.commercefoundry.global.properties.WithdrawalProperties;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.TransactionException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 고객 회원 탈퇴 (#884) — 미리보기와 실행.
 *
 * <p>member · shippingaddress 컨텍스트는 Processor 로만 부른다 — 다른 컨텍스트의 포트 · 리포지토리를 직접 부르지 않는다({@code architecture-guide.md} §3).
 * 그 컨텍스트의 예외(회원 없음 {@code AUTH_003} 등)는 번역 없이 올라간다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WithdrawalWebFacade implements WithdrawalWebUseCase {

    private static final int TRANSACTION_TIMEOUT_SECONDS = 5;

    private final MemberWithdrawalReconfirmationProcessor memberWithdrawalReconfirmationProcessor;
    private final MemberWithdrawalProcessor memberWithdrawalProcessor;
    private final ShippingAddressProcessor shippingAddressProcessor;
    private final WithdrawalPreviewProcessor withdrawalPreviewProcessor;
    private final WithdrawalWebPresenter withdrawalWebPresenter;
    private final WithdrawalProperties withdrawalProperties;
    private final PlatformTransactionManager transactionManager;

    /**
     * 트랜잭션을 여기 걸지 않는다 — order-service Feign 호출이 섞여 있어, 걸면 DB 커넥션을 쥔 채 원격 응답(최대 read timeout)을 기다린다
     * ({@code architecture-guide.md} §3 Facade). 회원 읽기는 {@link MemberWithdrawalProcessor} 의 짧은 읽기 트랜잭션에서 끝나고, 원격 호출은 그 밖이다.
     */
    @Override
    public WithdrawalPreviewResponse getMyWithdrawalPreview(long memberId) {
        List<SocialProvider> socialProviders = memberWithdrawalProcessor.getActiveCustomerSocialProviders(memberId);
        return withdrawalWebPresenter.toPreviewResponse(withdrawalPreviewProcessor.preview(memberId, socialProviders), withdrawalProperties.enabled());
    }

    /**
     * 재확인(Redis · BCrypt)과 주문 관측(Feign)은 트랜잭션 밖이고, 회원 · 배송지 쓰기만 짧은 트랜잭션 하나로 묶는다. 어느 하나가 실패하면 모두 되돌린다.
     *
     * <p>꺼져 있는지를 가장 먼저 본다 — 꺼진 환경에서는 DB · Redis · 원격 · 시도 계수를 건드리지 않는다.
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public WithdrawalResponse withdraw(long memberId, Instant accessIssuedAt, String tokenId, String currentPassword, String refreshToken) {
        if (!withdrawalProperties.enabled()) {
            throw new WithdrawalException(WithdrawalErrorCode.WITHDRAWAL_DISABLED);
        }
        Member confirmed = memberWithdrawalReconfirmationProcessor
            .reconfirm(memberId, accessIssuedAt, currentPassword, refreshToken, withdrawalProperties.recentLoginWindow())
            .orElseThrow(() -> new WithdrawalException(WithdrawalErrorCode.RECENT_LOGIN_REQUIRED));
        if (!withdrawalPreviewProcessor.isWithdrawable(memberId)) {
            throw new WithdrawalException(WithdrawalErrorCode.WITHDRAWAL_BLOCKED);
        }
        Instant withdrawnAt = withdrawInTransaction(confirmed, accessIssuedAt, tokenId, refreshToken);
        // 커밋한 뒤에만 온다. 먼저 끊으면 롤백됐을 때 회원은 그대로인데 로그인만 끊긴다
        memberWithdrawalProcessor.endCurrentSession(memberId, tokenId, refreshToken);
        log.info("member withdrawn: memberId={}", memberId);
        return withdrawalWebPresenter.toResponse(withdrawnAt);
    }

    /** 회원 행을 가장 먼저 잠근다. 잠그기 전에 이 트랜잭션에서 회원을 읽으면 잠근 뒤에도 옛 값을 받는다. 본문의 순서는 {@code security-guide.md} §13. */
    private Instant withdrawInTransaction(Member confirmed, Instant accessIssuedAt, String tokenId, String refreshToken) {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setTimeout(TRANSACTION_TIMEOUT_SECONDS);
        AtomicBoolean committing = new AtomicBoolean();
        try {
            return transaction.execute(status -> {
                Member locked = memberWithdrawalProcessor.lockForWithdrawal(confirmed, accessIssuedAt);
                shippingAddressProcessor.deleteAllOf(locked.id());
                Instant withdrawnAt = memberWithdrawalProcessor.withdraw(locked);
                committing.set(true);
                return withdrawnAt;
            });
        } catch (RuntimeException exception) {
            // 커밋 전에 난 실패만 롤백이 확실하다. 커밋 중의 실패는 이미 탈퇴했을 수 있어 "다시 시도"로 안내하지 않는다
            if (committing.get()) {
                log.error("member withdrawal commit result unknown: memberId={}", confirmed.id(), exception);
                // 이때는 모든 refresh 가 이미 폐기됐다. 탈퇴했을 수 있는 회원의 access 만 남기지 않는다
                memberWithdrawalProcessor.endCurrentSession(confirmed.id(), tokenId, refreshToken);
                throw new WithdrawalException(WithdrawalErrorCode.WITHDRAWAL_RESULT_UNKNOWN, exception);
            }
            if (isLockOrTimeout(exception)) {
                log.warn("member withdrawal rolled back by lock or timeout: memberId={}, exception={}", confirmed.id(), exception.getClass().getSimpleName());
                throw new WithdrawalException(WithdrawalErrorCode.WITHDRAWAL_BUSY, exception);
            }
            throw exception;
        }
    }

    /** 마지막 조건은 시간 상한이 문장과 문장 사이에 지난 경우다 — Hibernate 가 다음 SQL 을 보내지 않고 던지는데, Spring 은 시간 초과로 분류하지 않는다(#1921). */
    private static boolean isLockOrTimeout(RuntimeException exception) {
        return exception instanceof QueryTimeoutException || exception instanceof TransactionTimedOutException
            || exception instanceof PessimisticLockingFailureException
            || exception instanceof JpaSystemException && exception.getCause() instanceof TransactionException;
    }
}
