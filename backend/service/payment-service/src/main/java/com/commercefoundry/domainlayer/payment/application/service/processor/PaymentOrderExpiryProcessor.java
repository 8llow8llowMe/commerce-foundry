package com.commercefoundry.domainlayer.payment.application.service.processor;

import com.commercefoundry.domainlayer.payment.application.model.PaymentOrderExpiryOutcome;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentRepositoryPort;
import com.commercefoundry.domainlayer.payment.domain.model.Payment;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentAbortReason;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentStatus;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 만료된 주문의 결제 시도를 정리한다 ({@code payment-guide.md} §5-1, #892). 메서드 하나가 트랜잭션 하나이고 PG 를 부르지 않는다.
 *
 * <p>결제키 없는 READY 만 버린다 — 승인 요청(confirm)을 보낸 적이 없어 PG 에서 승인됐을 수 없다. 결제키가 있으면 승인됐을 수 있어 조회 없이 버리지 않고
 * 기존 경로(복구 스윕 · 웹훅 · 주문 회신)에 맡긴다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PaymentOrderExpiryProcessor {

    private final PaymentRepositoryPort paymentRepositoryPort;

    /**
     * 주문의 활성 결제 시도가 결제키 없는 READY 면 ABORTED({@link PaymentAbortReason#ORDER_EXPIRED})로 저장한다. 다시 받아도 결과가 같다 — 이미 버렸으면 활성 시도가 없다.
     *
     * @throws com.commercefoundry.domainlayer.payment.application.exception.PaymentPersistenceConflictException {@code VERSION} — 읽은 뒤 동시 승인 시작
     *     · 재준비가 먼저 바꿨다(롤백됨). 호출자가 새 트랜잭션에서 다시 읽는다
     */
    @Transactional
    public PaymentOrderExpiryOutcome abortUnstarted(long orderId) {
        Optional<Payment> active = paymentRepositoryPort.findActiveByOrderId(orderId);
        if (active.isEmpty()) {
            return PaymentOrderExpiryOutcome.NO_ACTIVE_PAYMENT;
        }
        Payment payment = active.get();
        if (payment.status() != PaymentStatus.READY || payment.paymentKey() != null) {
            log.info("payment left for recovery after order expiry. paymentId={}, status={}", payment.id(), payment.status());
            return PaymentOrderExpiryOutcome.APPROVAL_STARTED;
        }
        paymentRepositoryPort.save(payment.abort(PaymentAbortReason.ORDER_EXPIRED));
        log.info("payment aborted by order expiry. paymentId={}", payment.id());
        return PaymentOrderExpiryOutcome.ABORTED;
    }
}
