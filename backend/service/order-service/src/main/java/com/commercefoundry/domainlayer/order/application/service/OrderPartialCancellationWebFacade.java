package com.commercefoundry.domainlayer.order.application.service;

import com.commercefoundry.common.exception.RedactedThrowable;
import com.commercefoundry.domainlayer.order.application.command.OrderPartialCancellationCommand;
import com.commercefoundry.domainlayer.order.application.exception.ClaimRequestKeyConflictException;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.OrderPartialCancellationInfo;
import com.commercefoundry.domainlayer.order.application.port.in.OrderPartialCancellationWebUseCase;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderCancellationPipelineProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderPartialCancellationProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PessimisticLockException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 결제 후 고객 부분 취소 (#684 PR-4a, {@code order-flow-guide.md} §1-4 "접수"). <b>트랜잭션을 걸지 않는다</b> — 결제수단 확인(payment 조회)과 환불 · 재고 복원
 * (PG 취소 · product 복원)이 원격 호출이라, Facade 에 걸면 DB 커넥션 · 주문 행 잠금을 쥔 채 원격을 기다리고 원격이 성공한 뒤의 롤백으로 "PG 는 취소했는데 DB 는
 * 모르는" 상태가 생긴다. DB 구간은 Processor 의 짧은 트랜잭션(판정 · 접수 tx1 · 결과 읽기)으로 좁히고, 접수 뒤는 전체 취소와 같은 엔진이 잇는다.
 *
 * <p>흐름: 판정(읽기 — 재생이면 여기서 끝) → 결제수단 확인(원격) → 접수(tx1, 주문 NOWAIT 잠금) → 엔진 진행(환불 → 정리 → 복원) → 결과 읽기.
 * 로그에는 주문 · 클레임 아이디만 남긴다 — 회원 · 요청 본문 · 금액은 남기지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NEVER)
public class OrderPartialCancellationWebFacade implements OrderPartialCancellationWebUseCase {

    private final OrderPartialCancellationProcessor orderPartialCancellationProcessor;
    private final OrderCancellationPipelineProcessor orderCancellationPipelineProcessor;

    @Override
    public OrderPartialCancellationInfo requestPartialCancellation(OrderPartialCancellationCommand command) {
        OrderPartialCancellationProcessor.Preparation prepared = orderPartialCancellationProcessor.prepare(command);
        if (prepared.isReplay()) {
            return result(command, prepared.replay().id(), false);
        }
        orderPartialCancellationProcessor.requirePartiallyCancelablePayment(command, prepared.paymentId());
        OrderPartialCancellationProcessor.Requested requested;
        try {
            requested = orderPartialCancellationProcessor.request(command, prepared.paymentId());
        } catch (ConcurrencyFailureException | ClaimRequestKeyConflictException | OptimisticLockException | PessimisticLockException
                 | LockTimeoutException exception) {
            // 잠금(NOWAIT) · 버전 · 키에서 졌다 — 같은 키 · 같은 본문이 먼저 접수했으면 재생, 아니면 다시 판정할 수 없다(다시 조회 뒤 재시도 — 409 ORDER_025)
            Claim replay = orderPartialCancellationProcessor.findReplay(command).orElseThrow(() -> {
                log.warn("partial cancel lost to a concurrent change. orderId={}, error={}", command.orderId(), exception.getClass().getSimpleName());
                return new OrderException(OrderErrorCode.ORDER_CONCURRENTLY_CHANGED);
            });
            return result(command, replay.id(), false);
        }
        if (requested.created()) {
            try {
                orderCancellationPipelineProcessor.progress(requested.claim());
            } catch (RuntimeException exception) {
                if (exception instanceof OrderException failure && failure.getErrorCode() == OrderErrorCode.CANCELLATION_REFUND_RECORDING_UNAVAILABLE) {
                    throw failure;
                }
                // 접수는 커밋됐다 — 클레임의 다음 시각에 재시도 스케줄러가 같은 클레임으로 잇는다
                log.error("partial cancel pipeline interrupted after request. orderId={}, claimId={}, error={}", command.orderId(), requested.claim().id(),
                    exception.getClass().getSimpleName(), RedactedThrowable.of(exception));
            }
        }
        return result(command, requested.claim().id(), requested.created());
    }

    private OrderPartialCancellationInfo result(OrderPartialCancellationCommand command, long claimId, boolean created) {
        return orderPartialCancellationProcessor.result(command.memberId(), command.orderId(), claimId, created);
    }
}
