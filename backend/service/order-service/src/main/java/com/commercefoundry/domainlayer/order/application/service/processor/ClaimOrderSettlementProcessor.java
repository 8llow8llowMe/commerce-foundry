package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.ClaimOrderSettlementInfo;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimDecisionHistoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderPaymentRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimDecisionHistory.Kind;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Action;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Blocker;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Plan;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusHistory;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusTransitionException;
import com.commercefoundry.global.properties.ClaimOrderSettlementProperties;
import com.commercefoundry.global.properties.OrderCancellationProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.PessimisticLockException;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 정리 불가 취소의 어드민 주문 정리 DB 단계 (#695 PR-2, {@code order-flow-guide.md} §5 "주문 정리") — 미리보기({@link #preview}, 읽기 전용 · 잠금 없음)와
 * 실행({@link #settle}, 주문 → 클레임 NOWAIT 잠금 · 재판정 · 저장)이다. 판정은 둘 다 {@link ClaimOrderSettlementPolicy#plan} 하나다.
 *
 * <p><b>새 환불을 부르지 않는다</b> — 환불은 이미 기록돼 있다. 결제 취소 · 재고 복원 포트와 payment internal client 를 주입받지 않는다
 * ({@code OrderServiceArchitectureTest} 가 고정한다). 재고 복원은 커밋 뒤 부르는 쪽(Facade, PR-3)이 클레임이 REFUNDED 일 때만 기존 파이프라인
 * ({@link OrderCancellationPipelineProcessor#progress})으로 잇고, 미확정 · 응답 유실은 재시도 스케줄러가 같은 클레임으로 잇는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ClaimOrderSettlementProcessor {
    private final ClaimDecisionHistoryPort decisionHistory;
    private final ClaimRepositoryPort claimRepositoryPort;
    private final OrderRepositoryPort orderRepositoryPort;
    private final OrderPaymentRepositoryPort orderPaymentRepositoryPort;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    /** 재고 복원을 이어 갈 재시도 스케줄러 게이트({@link OrderCancellationProperties#paidCancellationOpen()}) · 선점 lease. */
    private final OrderCancellationProperties cancellationProperties;
    private final ClaimOrderSettlementProperties settlementProperties;
    private final Clock clock;

    /**
     * 미리보기 — 아무것도 쓰지 않고 잠그지 않는다. 정리 대상이 아니어도 막힌 이유({@link Blocker#NOT_TARGET})로 정상 반환한다. 기능이 꺼져 있으면
     * {@link Blocker#FEATURE_OFF}, 재고 복원이 이어지는 정리인데 재시도 스케줄러가 꺼져 있으면 {@link Blocker#AUTO_PROCESSING_OFF} 다(판정이 통과했을 때만).
     *
     * @throws OrderException 클레임 없음 {@code NOT_FOUND_CLAIM}
     */
    @Transactional(readOnly = true, timeout = 5)
    public ClaimOrderSettlementInfo preview(long claimId) {
        Claim claim = claimRepositoryPort.findById(claimId).orElseThrow(() -> new OrderException(OrderErrorCode.NOT_FOUND_CLAIM));
        Optional<Order> order = orderRepositoryPort.findById(claim.orderId());
        if (order.isEmpty()) {
            log.error("order settlement preview found no order for claim. claimId={}, orderId={}", claim.id(), claim.orderId());
            return ClaimOrderSettlementInfo.orderMissing(claim, settlementProperties.enabled() ? null : Blocker.FEATURE_OFF);
        }
        Plan plan = plan(claim, order.get());
        return ClaimOrderSettlementInfo.of(claim, order.get().status(), plan, configurationBlocker(plan));
    }

    /**
     * 실행 — 한 트랜잭션이다. 순서는 기능 꺼짐(503 {@code ORDER_077}) → 잠금 전 읽기(없음 404 {@code ORDER_032} · 화면 버전 409 {@code ORDER_037} ·
     * 정리 불가 취소가 아님 409 {@code ORDER_041}) → 주문 → 클레임 NOWAIT 잠금(지면 409 {@code ORDER_037}) → 잠근 클레임 버전 재대조(409 {@code ORDER_037}) →
     * 같은 주문의 클레임 · 결제 완료 기록으로 판정 → 판정 불가 · 다른 열린 취소 409 {@code ORDER_074}, 돈 대조 불일치 409 {@code ORDER_075} →
     * 화면의 정리 방법과 다름 409 {@code ORDER_076} → 재고 복원이 이어지는데 재시도 스케줄러 꺼짐 503 {@code ORDER_040} → 저장이다.
     * 거절은 모두 저장 전이다(저장 0건).
     *
     * <p>저장 — 클레임(재고 복원이 이어지면 {@link Claim#settleOrderByAdmin} REFUNDED + lease, 출고 뒤 종결이면 {@link Claim#closeUnsettledByAdmin} COMPLETED) ·
     * 결정 이력 1행({@link Kind#ORDER_SETTLEMENT}, 직전 실패 코드 {@code ORDER_STATUS_UNEXPECTED}) · 주문이 바뀌면 {@link Order#settleUnsettledCancellation} +
     * {@code ADMIN} 이력 1행(직전 상태 → 결과, 사유)이 한 커밋이다. 재고 복원은 부르지 않는다.
     *
     * @param expectedVersion 운영자가 미리보기에서 본 클레임 버전
     * @param expectedAction 운영자가 미리보기에서 본 정리 방법
     * @return 저장된 클레임(올라간 버전) — REFUNDED 면 부르는 쪽이 커밋 뒤 재고 복원을 잇는다
     * @throws OrderException 위 순서의 코드 · 저장 경합 {@code CLAIM_CONCURRENTLY_CHANGED}
     */
    @Transactional(timeout = 5)
    public Claim settle(long claimId, long expectedVersion, Action expectedAction, String reason, long adminId) {
        Objects.requireNonNull(expectedAction, "expectedAction");
        if (!settlementProperties.enabled()) {
            throw new OrderException(OrderErrorCode.CLAIM_ORDER_SETTLEMENT_UNAVAILABLE);
        }
        Claim candidate = loadCandidate(claimId, expectedVersion);
        Order order;
        Claim claim;
        try {
            // 주문 → 클레임 순서로 잠근다(§1-2). 잠근 클레임의 버전을 화면 버전과 다시 대조한다 — 첫 읽기와 잠금 사이에 다른 쪽이 바꿨으면 그 값으로 판정하지 않는다
            order = orderRepositoryPort.findByIdForUpdate(candidate.orderId()).orElseThrow(() -> orderMissing(candidate));
            claim = claimRepositoryPort.findByIdForUpdate(claimId).orElseThrow(() -> new OrderException(OrderErrorCode.NOT_FOUND_CLAIM));
        } catch (PessimisticLockingFailureException | PessimisticLockException | LockTimeoutException exception) {
            // 같은 주문의 고객 요청 · 환불 기록 · 다른 운영자가 잡고 있다 — 기다리지 않고 화면을 다시 읽게 한다
            throw new OrderException(OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        }
        if (!Objects.equals(claim.version(), expectedVersion)) {
            throw new OrderException(OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        }
        Plan plan = plan(claim, order);
        requireSettleable(claim, order, plan, expectedAction);
        Instant now = clock.instant();
        Claim.Decision decision = new Claim.Decision(reason, adminId, now, claim.failureCode());
        Claim settledClaim = plan.restoresStock()
            ? claim.settleOrderByAdmin(decision, now.plus(cancellationProperties.retry().lease())) : claim.closeUnsettledByAdmin(decision);
        Order settledOrder = settleOrder(claim, order, plan);
        Claim saved;
        try {
            saved = claimRepositoryPort.update(settledClaim);
            decisionHistory.append(saved, Kind.ORDER_SETTLEMENT);
            if (settledOrder.status() != order.status()) {
                orderRepositoryPort.saveStatusChange(settledOrder,
                    OrderStatusHistory.changedByAdmin(snowflakeIdGenerator.generateId(), order, settledOrder, adminId, reason));
            }
        } catch (OptimisticLockingFailureException exception) {
            throw new OrderException(OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        } catch (PessimisticLockingFailureException | PessimisticLockException | LockTimeoutException exception) {
            // 잠근 뒤에도 DB 가 잠금 대기 · 교착으로 이쪽을 끊으면 500 이 아니라 같은 동시 변경으로 답한다
            throw new OrderException(OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        }
        log.warn("unsettled cancellation settled by admin without refund call. claimId={}, orderId={}, paymentId={}, action={}, claimStatus={}, orderStatus={} -> {}, "
            + "adminId={}", claim.id(), order.id(), claim.paymentId(), plan.action(), saved.status(), order.status(), settledOrder.status(), adminId);
        return saved;
    }

    /** 잠금 전 읽기 — 없음 → 화면 버전 → 정리 불가 취소. 후보가 아니면 주문을 잠그지 않는다 — 잠금은 실제로 바꿀 요청만 잡는다. */
    private Claim loadCandidate(long claimId, long expectedVersion) {
        Claim claim = claimRepositoryPort.findById(claimId).orElseThrow(() -> new OrderException(OrderErrorCode.NOT_FOUND_CLAIM));
        if (!Objects.equals(claim.version(), expectedVersion)) {
            throw new OrderException(OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        }
        if (!claim.isUnsettledCancellation()) {
            log.warn("order settlement refused, claim is not an unsettled cancellation. claimId={}, type={}, status={}, failureCode={}", claim.id(),
                claim.type(), claim.status(), claim.failureCode());
            throw new OrderException(OrderErrorCode.CLAIM_DECISION_NOT_ALLOWED);
        }
        return claim;
    }

    private Plan plan(Claim claim, Order order) {
        return ClaimOrderSettlementPolicy.plan(claim, order, claimRepositoryPort.findAllByOrderId(order.id()),
            orderPaymentRepositoryPort.findPaidByOrderId(order.id()).orElse(null));
    }

    /** 판정이 막혔거나 화면과 다르거나 재고 복원을 이어 갈 쪽이 없으면 저장 전에 거절한다. */
    private void requireSettleable(Claim claim, Order order, Plan plan, Action expectedAction) {
        if (plan.blocker() != null) {
            log.warn("order settlement refused. claimId={}, orderId={}, orderStatus={}, blocker={}", claim.id(), order.id(), order.status(), plan.blocker());
            throw new OrderException(switch (plan.blocker()) {
                case NOT_TARGET -> OrderErrorCode.CLAIM_DECISION_NOT_ALLOWED;
                case REFUND_TOTAL_MISMATCH -> OrderErrorCode.CLAIM_ORDER_SETTLEMENT_REFUND_MISMATCH;
                default -> OrderErrorCode.CLAIM_ORDER_SETTLEMENT_NOT_DECIDABLE;
            });
        }
        if (plan.action() != expectedAction) {
            log.warn("order settlement refused, action changed. claimId={}, orderId={}, expected={}, actual={}", claim.id(), order.id(), expectedAction,
                plan.action());
            throw new OrderException(OrderErrorCode.CLAIM_ORDER_SETTLEMENT_ACTION_CHANGED);
        }
        // 재고 복원이 미확정으로 끝나면 스케줄러가 이어야 한다 — 다시 시도 · 수동 환불 확정과 같은 게이트다
        if (plan.restoresStock() && !cancellationProperties.paidCancellationOpen()) {
            throw new OrderException(OrderErrorCode.CLAIM_RETRY_UNAVAILABLE);
        }
    }

    /** 주문 정리 — 판정과 같은 규칙을 도메인이 한 번 더 지킨다. 어긋나면(코드 결함) 저장하지 않고 판정 불가로 거절한다. */
    private static Order settleOrder(Claim claim, Order order, Plan plan) {
        try {
            Order settled = plan.outcome() == null ? order : order.settleUnsettledCancellation(plan.outcome());
            if (settled.status() != plan.nextOrderStatus()) {
                throw new OrderStatusTransitionException(order.status(), plan.nextOrderStatus());
            }
            return settled;
        } catch (OrderStatusTransitionException invalid) {
            log.error("order settlement refused, order transition disagrees with plan. claimId={}, orderId={}, orderStatus={}, action={}", claim.id(),
                order.id(), order.status(), plan.action());
            throw new OrderException(OrderErrorCode.CLAIM_ORDER_SETTLEMENT_NOT_DECIDABLE);
        }
    }

    /** 미리보기의 설정 막힘 — 기능 꺼짐이 먼저, 재시도 스케줄러 꺼짐은 재고 복원이 이어지는 판정에만. */
    private Blocker configurationBlocker(Plan plan) {
        if (!settlementProperties.enabled()) {
            return Blocker.FEATURE_OFF;
        }
        return plan.restoresStock() && !cancellationProperties.paidCancellationOpen() ? Blocker.AUTO_PROCESSING_OFF : null;
    }

    /** 저장된 클레임의 주문이 없다 — 데이터 이상이라 error 로 남기고 판정 불가로 거절한다. */
    private static OrderException orderMissing(Claim claim) {
        log.error("order settlement refused, claim has no order. claimId={}, orderId={}", claim.id(), claim.orderId());
        return new OrderException(OrderErrorCode.CLAIM_ORDER_SETTLEMENT_NOT_DECIDABLE);
    }
}
