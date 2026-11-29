package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.exception.StockReservationException;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.model.CancellationStepOutcome;
import com.commercefoundry.domainlayer.order.application.port.out.CancellationMetricsPort;
import com.commercefoundry.domainlayer.order.application.port.out.PaymentCancelPort;
import com.commercefoundry.domainlayer.order.application.port.out.StockRestorationPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimItem;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderQuoteLine;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.PessimisticLockException;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 결제 후 취소 클레임의 남은 단계를 잇는다 (#16 PR-2, {@code order-flow-guide.md} §5) — 환불 대기면 환불(ext1) → 결과 반영(tx2), 복원 대기면 재고 복원(ext2) →
 * 결과 반영(tx3). 고객 요청(접수 직후)과 재시도 스케줄러(선점 직후)가 같은 이 경로를 쓴다.
 *
 * <p><b>트랜잭션을 걸지 않는다</b> — 환불은 PG 취소를 기다리는 긴 원격 호출이라 DB 커넥션을 쥔 채 기다리지 않고, 원격이 성공한 뒤 롤백돼 "PG 는 취소했는데 DB 는 모르는"
 * 창을 만들지 않으려고 DB 구간만 {@link OrderCancellationProcessor} 의 짧은 트랜잭션으로 나눈다. 그 사이 끊겨도 클레임이 남아 같은 클레임 아이디 · 저장된 금액으로
 * 다시 보낸다(payment · product 둘 다 클레임 아이디로 멱등).
 *
 * <p>승인된 반품(#17 B2a)도 이 경로 하나를 같이 쓴다 — 새 파이프라인을 두지 않는다. 유형이 가르는 것은 환불 대기 상태({@link Claim#isAwaitingRefund()}),
 * 복원 사유 · 생략뿐이다(재조회는 두 유형 모두 클레임 아이디, #684 PR-2). 로그 문구("cancellation …")는 반품도 그대로 쓴다 — 클레임 아이디로 유형을 가린다.
 * 재고 복원은 이번 클레임의 항목 수량만 보낸다 — 부분 취소 뒤 전체 취소면 남은 수량만이다(claimId 멱등).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderCancellationPipelineProcessor {

    /** 클레임 항목이 주문 스냅숏과 맞지 않아 복원 수량을 만들 수 없다 — 다시 해도 같아 바로 종결한다. */
    public static final String RESTORATION_DATA_INVALID = "RESTORATION_DATA_INVALID";

    private final OrderCancellationProcessor orderCancellationProcessor;
    private final PaymentCancelPort paymentCancelPort;
    private final StockRestorationPort stockRestorationPort;
    private final CancellationMetricsPort cancellationMetricsPort;

    /**
     * 클레임 상태에 맞는 남은 단계를 실행한다. 실패 · 복원 결과의 낙관적 충돌은 멈추지만, 확정 환불은 동일 요청 검증 후 두 번의 CAS와 짧은 행 잠금 경계를 쓴다.
     * 이미 환불 이후 단계면 현재 실행의 복원을 중단한다. 확정 환불 기록의 DB · 잠금 · 커밋 실패는 전용 503으로 전달하며 환불 실패 횟수로 세지 않는다.
     *
     * @param claim 접수 · 선점에서 막 저장한 클레임(버전 포함)
     * @return 현재 실행이 마지막으로 저장한 클레임. 다른 실행이 환불을 반영했거나 일반 버전 충돌로 멈췄으면 직전 값(조회 응답의 정본이 아님)
     */
    @Transactional(propagation = Propagation.NEVER)
    public Claim progress(Claim claim) {
        Claim current = claim;
        try {
            // 환불 대기는 유형별이다(취소 REQUESTED · 반품 APPROVED) — 승인 전 반품(REQUESTED)은 아무 단계도 하지 않는다
            if (current.isAwaitingRefund()) {
                Optional<Claim> recorded = recordRefund(current, refund(current));
                if (recorded.isEmpty()) {
                    return current;
                }
                current = recorded.get();
                alertIfUnsettled(current);
            }
            if (current.status() == Claim.Status.REFUNDED) {
                Order order = orderCancellationProcessor.getOrder(current.orderId());
                current = orderCancellationProcessor.recordRestoration(current, restore(current, order));
            }
        } catch (OptimisticLockingFailureException exception) {
            logLostVersion(current, exception);
        }
        return current;
    }

    /**
     * 확정 성공은 실패와 달리 소진 후 버리지 않는다. 두 번의 CAS 뒤 별도 행 잠금 TX로 넘기며 모든 미기록 실패를 503으로 구분한다.
     *
     * <p>tx2 의 주문 NOWAIT 잠금에서 지면(#684 PR-2) 클레임 아이디로 다시 읽어, 다른 쪽(스케줄러 · 운영자 · 같은 클레임의 다른 실행)이 이 환불을 이미 기록했으면
     * 이미 반영된 경우와 같이 빈 값으로 끝낸다(복원은 그쪽이 잇는다). 기록되지 않았으면 그대로 503 이다 — 클레임은 lease 로 남아 스케줄러가 같은 클레임으로 다시 보낸다.
     */
    private Optional<Claim> recordRefund(Claim source, CancellationStepOutcome outcome) {
        if (outcome.kind() != CancellationStepOutcome.Kind.DONE) {
            return Optional.of(orderCancellationProcessor.recordRefund(source, outcome));
        }
        try {
            Claim current = source;
            int lockRetries = 0;
            for (int attempt = 0; attempt < 2; ) {
                try {
                    return Optional.of(orderCancellationProcessor.recordRefund(current, outcome));
                } catch (OptimisticLockingFailureException conflict) {
                    if (attempt == 1) {
                        break;
                    }
                    attempt++;
                    current = reload(source).orElseThrow(() -> new IllegalStateException("claim not found"));
                    if (!source.hasSameRefundRequest(current)) {
                        throw new IllegalStateException("refund request changed");
                    }
                    if (current.hasRecordedRefund()) {
                        return Optional.empty();
                    }
                } catch (PessimisticLockingFailureException | PessimisticLockException | LockTimeoutException locked) {
                    if (recordedElsewhere(source)) {
                        return Optional.empty();
                    }
                    // 주문을 쥔 쪽은 짧은 트랜잭션이다(같은 주문의 접수 · 재생 판정 · 반품 결정) — 잠깐 기다려 다시 잡고, 소진하면 503 그대로(#788)
                    if (lockRetries >= ORDER_LOCK_RETRY_DELAYS_MILLIS.length) {
                        throw locked;
                    }
                    pauseBeforeOrderLockRetry(ORDER_LOCK_RETRY_DELAYS_MILLIS[lockRetries++], locked);
                }
            }
            return orderCancellationProcessor.recordConfirmedRefundWithLock(source);
        } catch (RuntimeException failure) {
            throw new OrderException(OrderErrorCode.CANCELLATION_REFUND_RECORDING_UNAVAILABLE, failure);
        }
    }

    /**
     * 데이터 이상 경보 (#684 PR-4 머지 조건 ②) — 이번 실행의 환불 확정 반영(tx2)이 취소 클레임을 {@code RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED)} 로 닫았으면
     * (환불은 나갔는데 주문을 정리하지 못했다 — 주문은 취소 요청에 갇혀 출고가 보류된다) 고정 표지 ERROR 로그(아이디만)와 지표를 남긴다. 커밋된 결과만 본다 —
     * 저장에서 진 반영은 여기 오지 않는다. 수습 절차는 #695 다. 반품의 같은 실패는 주문이 반품 요청에 머물러 출고와 무관해 세지 않는다.
     */
    private void alertIfUnsettled(Claim recorded) {
        if (recorded.type() != Claim.Type.CANCELLATION || recorded.status() != Claim.Status.RESTORATION_FAILED
            || !OrderCancellationProcessor.ORDER_STATUS_UNEXPECTED.equals(recorded.failureCode())) {
            return;
        }
        boolean partial = !Claim.isReservedCancellationKey(recorded.orderId(), recorded.requestKey());
        log.error("CANCELLATION_UNSETTLED refunded cancellation could not settle its order, shipment on hold, operator recovery required (#695). claimId={}, "
            + "orderId={}, paymentId={}, partial={}", recorded.id(), recorded.orderId(), recorded.paymentId(), partial);
        cancellationMetricsPort.recordUnsettledCancellation(partial);
    }

    /**
     * 같은 클레임의 지금 저장된 값 — 클레임 아이디로 읽는다. 반품(#17 B2a)도 취소(#684 PR-2 — 부분 취소가 있으면 한 주문에 취소 클레임이 여럿이다)도
     * 주문에 여럿일 수 있어 주문의 결정적 키로 읽지 않는다. payment 의 환불 멱등 키도 같은 클레임 아이디다.
     */
    private Optional<Claim> reload(Claim source) {
        return orderCancellationProcessor.findClaimById(source.id());
    }

    /**
     * 확정 환불 기록(tx2)이 주문 NOWAIT 잠금에서 진 뒤 다시 잡기 전 대기 (#788) — 합 350ms 로 트랜잭션 상한(5초)보다 훨씬 짧다. 트랜잭션 밖(이 클래스는
     * {@code NEVER})에서 기다려 커넥션을 쥐지 않는다. 소진하면 기존대로 503 {@code ORDER_036} 이고 환불 시도 횟수로 세지 않는다.
     */
    static final long[] ORDER_LOCK_RETRY_DELAYS_MILLIS = {50, 100, 200};

    /** 다음 잠금 시도 전 잠깐 쉰다. 인터럽트되면 인터럽트 상태를 되살리고 원래 잠금 실패를 그대로 던진다(503). */
    private static void pauseBeforeOrderLockRetry(long millis, RuntimeException locked) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw locked;
        }
    }

    /** 주문 잠금에서 진 뒤 — 같은 환불 요청이 이미 기록됐는가(다른 쪽이 반영). 요청이 바뀌었으면 데이터 이상이라 예외다(503). */
    private boolean recordedElsewhere(Claim source) {
        Claim current = reload(source).orElseThrow(() -> new IllegalStateException("claim not found"));
        if (!source.hasSameRefundRequest(current)) {
            throw new IllegalStateException("refund request changed");
        }
        if (current.hasRecordedRefund()) {
            log.info("cancellation refund already recorded elsewhere while order was locked, stopping. claimId={}, status={}", current.id(), current.status());
            return true;
        }
        return false;
    }

    /** ext1 — 저장된 결제 아이디 · 환불액만 보낸다(다시 계산하지 않는다, {@code PAYMENT_019} 방지). Feign 밖 예외(토큰 발급 실패 등)도 미확정이다. */
    private CancellationStepOutcome refund(Claim claim) {
        PaymentCancelQueryResult result;
        try {
            result = paymentCancelPort.cancel(claim.paymentId(), claim.id(), claim.expectedRefund());
        } catch (RuntimeException exception) {
            log.warn("cancellation refund call failed, will retry. claimId={}, error={}", claim.id(), exception.getClass().getSimpleName());
            return CancellationStepOutcome.retry();
        }
        return switch (result.outcome()) {
            case SUCCEEDED -> CancellationStepOutcome.done();
            case REJECTED -> CancellationStepOutcome.failed(result.failureCode());
            case UNKNOWN -> CancellationStepOutcome.retry();
        };
    }

    /**
     * ext2 — 주문의 확정 선점에서 클레임 항목 수량을 SKU 별로 묶어 복원한다. 실패 코드는 환불(원격 {@code PAYMENT_*} 코드)과 같게 product 의 원격 오류 코드로 남긴다 —
     * 어댑터가 그 코드에서 사유를 갈랐으므로 사유 → 코드는 1:1 이다.
     *
     * <ul>
     *   <li>027 {@code NOT_CONFIRMED} · 028 {@code QUANTITY_EXCEEDED} · 029 {@code RESTORATION_MISMATCH} · 003 {@code NOT_FOUND} — 종결(다시 해도 같다)</li>
     *   <li>클레임 항목이 주문에 없음 — 종결 {@link #RESTORATION_DATA_INVALID}(호출하지 않는다)</li>
     *   <li>026 · 030 · 031 {@code CONFLICT} · 모르는 4xx {@code REJECTED} · 전송 실패 · 타임아웃 · 5xx · 서킷 · 계약 위반 {@code UNKNOWN} · 그 밖의 예외 — 미확정</li>
     * </ul>
     *
     * <p>복원 사유는 클레임 유형에서만 나온다(취소 {@code CANCELLATION} · 반품 {@code RETURN}, #17 B2a) — 같은 클레임 아이디의 사유가 바뀌면 product 가 029 로 거절한다.
     * 재고로 되돌리지 않는 반품({@link Claim#requiresRestoration()} 이 아님)은 부르지 않고 완료다 — 보통은 환불 기록 때 이미 COMPLETED 라 여기 오지 않는다.
     * 복원은 주문 상태를 보지 않는다 — 반품 정리 뒤 배송 완료 · 구매 확정으로 간 주문의 환불된 반품도 복원한다.
     */
    private CancellationStepOutcome restore(Claim claim, Order order) {
        if (!claim.requiresRestoration()) {
            return CancellationStepOutcome.done();
        }
        SortedMap<Long, Integer> quantities;
        try {
            quantities = quantitiesBySkuId(claim, order);
        } catch (IllegalStateException exception) {
            log.error("cancellation claim items do not match order snapshot. claimId={}, orderId={}", claim.id(), claim.orderId());
            return CancellationStepOutcome.failed(RESTORATION_DATA_INVALID);
        }
        try {
            if (claim.type() == Claim.Type.RETURN) {
                stockRestorationPort.restoreReturn(claim.id(), order.stockReservationId(), quantities);
            } else {
                stockRestorationPort.restoreCancellation(claim.id(), order.stockReservationId(), quantities);
            }
            return CancellationStepOutcome.done();
        } catch (StockReservationException exception) {
            String code = switch (exception.getFailure()) {
                case NOT_CONFIRMED -> "PRODUCT_027";
                case QUANTITY_EXCEEDED -> "PRODUCT_028";
                case RESTORATION_MISMATCH -> "PRODUCT_029";
                case NOT_FOUND -> "PRODUCT_003";
                default -> null;
            };
            if (code != null) {
                return CancellationStepOutcome.failed(code);
            }
            log.warn("cancellation stock restoration failed, will retry. claimId={}, failure={}", claim.id(), exception.getFailure());
            return CancellationStepOutcome.retry();
        } catch (RuntimeException exception) {
            log.warn("cancellation stock restoration call failed, will retry. claimId={}, error={}", claim.id(), exception.getClass().getSimpleName());
            return CancellationStepOutcome.retry();
        }
    }

    /** 주문 버전 충돌(출고 · 다른 상태 변경과 경합)은 warn, 클레임 버전 충돌(다른 워커가 처리)은 info 로 나눠 남긴다. */
    private static void logLostVersion(Claim claim, OptimisticLockingFailureException exception) {
        String entity = exception instanceof ObjectOptimisticLockingFailureException objectLock ? objectLock.getPersistentClassName() : null;
        if (entity != null && entity.endsWith("OrderEntity")) {
            log.warn("cancellation step lost to a concurrent order change, stopping. claimId={}, orderId={}, status={}", claim.id(), claim.orderId(),
                claim.status());
            return;
        }
        log.info("cancellation claim progressed elsewhere, stopping. claimId={}, status={}", claim.id(), claim.status());
    }

    /** 클레임 항목(주문 항목 아이디 · 수량)을 주문 스냅숏의 SKU 로 바꿔 SKU 아이디 오름차순으로 합친다 — 같은 클레임이면 늘 같은 값이다. */
    static SortedMap<Long, Integer> quantitiesBySkuId(Claim claim, Order order) {
        SortedMap<Long, Integer> quantities = new TreeMap<>();
        for (ClaimItem item : claim.items()) {
            int index = order.itemIds().indexOf(item.orderItemId());
            if (index < 0) {
                throw new IllegalStateException("claim item not in order: claimId=" + claim.id() + ", orderItemId=" + item.orderItemId());
            }
            OrderQuoteLine line = order.quote().lines().get(index);
            quantities.merge(line.skuId(), item.quantity(), Math::addExact);
        }
        return quantities;
    }
}
