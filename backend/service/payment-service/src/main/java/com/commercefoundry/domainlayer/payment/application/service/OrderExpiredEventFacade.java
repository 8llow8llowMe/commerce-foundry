package com.commercefoundry.domainlayer.payment.application.service;

import com.commercefoundry.domainlayer.payment.application.command.OrderExpiredCommand;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentPersistenceConflictException;
import com.commercefoundry.domainlayer.payment.application.model.PaymentOrderExpiryOutcome;
import com.commercefoundry.domainlayer.payment.application.port.in.OrderExpiredEventUseCase;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentOrderExpiryProcessor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 주문 만료 이벤트 → 결제 시도 정리 (#892, {@code payment-guide.md} §5-1). 트랜잭션은 Processor 에 있다 — 버전 충돌로 롤백된 트랜잭션에서는 다시 읽을 수 없어
 * 새 트랜잭션으로 한 번 더 판정한다. 바깥 트랜잭션 안에서 불리면 다시 읽기가 같은 트랜잭션이 되므로 {@code NEVER} 로 막는다.
 *
 * <p>충돌은 정상 경합이다. 동시 승인 시작이 먼저 커밋했으면 다시 읽은 결과가 {@code APPROVAL_STARTED} 다 — 승인 요청은 그 커밋 뒤에만 나가므로 이쪽이 이기면
 * 승인 시작이 버전 충돌로 PG 를 부르지 않는다. 재준비(새 READY)가 먼저였으면 새 READY 를 버린다 — 주문이 만료돼 그 시도도 결제할 수 없다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NEVER)
public class OrderExpiredEventFacade implements OrderExpiredEventUseCase {

    private final PaymentOrderExpiryProcessor paymentOrderExpiryProcessor;

    @Override
    public PaymentOrderExpiryOutcome handle(OrderExpiredCommand command) {
        try {
            return paymentOrderExpiryProcessor.abortUnstarted(command.orderId());
        } catch (PaymentPersistenceConflictException conflict) {
            if (conflict.getKind() != PaymentPersistenceConflictException.Kind.VERSION) {
                throw conflict;
            }
            log.warn("payment order expiry conflicted, re-reading. eventId={}", command.eventId());
            // 두 번째 충돌은 올린다 — 컨슈머 재시도가 새로 읽는다
            return paymentOrderExpiryProcessor.abortUnstarted(command.orderId());
        }
    }
}
