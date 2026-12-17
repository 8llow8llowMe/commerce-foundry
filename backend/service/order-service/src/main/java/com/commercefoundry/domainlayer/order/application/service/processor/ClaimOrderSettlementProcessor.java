package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.ClaimOrderSettlementPreviewInfo;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimDecisionHistoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderPaymentRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimDecisionHistory.Kind;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Action;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Plan;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusHistory;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusTransitionException;
import com.commercefoundry.global.properties.ClaimOrderSettlementProperties;
import com.commercefoundry.global.properties.OrderAutoConfirmationProperties;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 정리 불가 취소 · 반품의 어드민 주문 정리 DB 단계 (#695 PR-2 · PR-4, {@code order-flow-guide.md} §5 "주문 정리") — 미리보기({@link #preview}, 읽기 전용 · 잠금 없음)와
 * 실행({@link #settle}, 주문 → 클레임 NOWAIT 잠금 · 재판정 · 저장)이다. 판정은 둘 다 {@link ClaimOrderSettlementPolicy#plan} 하나이고, 설정(기능 · 재시도
 * 스케줄러)을 더한 최종 막힘 이유는 이 클래스 한 곳({@link #previewBlocker} · {@link #requireSettleable})이 정한다.
 *
 * <p><b>새 환불을 부르지 않는다</b> — 환불은 이미 기록돼 있다. 결제 취소 · 재고 복원 포트, payment internal client, 다른 Processor 를 주입받지 않는다
 * ({@code OrderServiceArchitectureTest} 가 고정한다). 재고 복원은 커밋 뒤 부르는 쪽(Facade, PR-3)이 클레임이 REFUNDED 일 때만 기존 파이프라인
 * ({@code OrderCancellationPipelineProcessor#progress})으로 잇고, 미확정 · 응답 유실은 재시도 스케줄러가 같은 클레임으로 잇는다.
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
    /** 반품 정리로 배송 완료에 돌아갈 때의 자동 구매 확정 기한(#722) — 정상 반품 정리와 같은 재접수 유예다. */
    private final OrderAutoConfirmationProperties autoConfirmationProperties;
    private final Clock clock;

    /**
     * 미리보기 — 아무것도 쓰지 않고 잠그지 않는다. 정리 대상이 아니어도 막힌 이유로 정상 반환한다. 최종 막힘 이유의 우선순위는 기능 꺼짐 → 데이터 이유 →
     * 자동 처리 꺼짐(판정이 통과했고 재고 복원이 이어질 때만)이다.
     *
     * @throws OrderException 클레임 없음 {@code NOT_FOUND_CLAIM}
     */
    @Transactional(readOnly = true, timeout = 5)
    public ClaimOrderSettlementPreviewInfo preview(long claimId) {
        Claim claim = claimRepositoryPort.findById(claimId).orElseThrow(() -> new OrderException(OrderErrorCode.NOT_FOUND_CLAIM));
        Optional<Order> order = orderRepositoryPort.findById(claim.orderId());
        if (order.isEmpty()) {
            log.error("order settlement preview found no order for claim. claimId={}, orderId={}", claim.id(), claim.orderId());
            return ClaimOrderSettlementPreviewInfo.orderMissing(claim, orderMissingBlocker(claim));
        }
        Plan plan = plan(claim, order.get());
        return ClaimOrderSettlementPreviewInfo.of(claim, order.get().status(), plan, previewBlocker(plan));
    }

    /**
     * 실행 — 한 트랜잭션이다. 순서는 기능 꺼짐(503 {@code ORDER_077}) → 잠금 전 읽기(없음 404 {@code ORDER_032} · 화면 버전 409 {@code ORDER_037} ·
     * 정리 불가 취소 · 반품이 아님 409 {@code ORDER_041}) → 주문 → 클레임 NOWAIT 잠금(지면 409 {@code ORDER_037}) → 잠근 클레임 버전 재대조(409 {@code ORDER_037}) →
     * 잠근 주문 상태가 화면 주문 상태와 다름(409 {@code ORDER_076}) → 같은 주문의 클레임 · 결제 완료 기록으로 판정 → 판정 불가 · 다른 열린 취소 409
     * {@code ORDER_074}, 돈 대조 불일치 409 {@code ORDER_075} → 화면의 정리 방법과 다름 409 {@code ORDER_076} → 재고 복원이 이어지는데 재시도 스케줄러 꺼짐
     * 503 {@code ORDER_040} → 저장이다. 거절은 모두 저장 전이다(저장 0건).
     *
     * <p>저장 — 클레임(재고 복원이 이어지면 {@link Claim#settleOrderByAdmin} REFUNDED + lease, 아니면 — 출고 뒤 종결 취소 · 재고로 되돌리지 않는 반품 —
     * {@link Claim#closeUnsettledByAdmin} COMPLETED) · 결정 이력 1행({@link Kind#ORDER_SETTLEMENT}, 직전 실패 코드 {@code ORDER_STATUS_UNEXPECTED}) · 주문이 바뀌면
     * {@link Order#settleUnsettledCancellation} · {@link Order#settleUnsettledReturn} + {@code ADMIN} 이력 1행(직전 상태 → 결과, 사유)이 한 커밋이다.
     * 결정 이력이 DB 제약에 막히면(운영 DDL 미적용 의심) 503 {@code ORDER_077} 로 전부 되돌린다. 재고 복원은 부르지 않는다.
     *
     * @param expectedVersion 운영자가 미리보기에서 본 클레임 버전
     * @param expectedOrderStatus 운영자가 미리보기에서 본 주문 상태({@link ClaimOrderSettlementPreviewInfo#orderStatus()}) — 같은 정리 방법 이름이 다른 상황에서
     *     통과하지 않게 한 번 더 묶는다
     * @param expectedAction 운영자가 미리보기에서 본 정리 방법
     * @return 저장된 클레임(올라간 버전) — REFUNDED 면 부르는 쪽이 커밋 뒤 재고 복원을 잇는다
     * @throws OrderException 위 순서의 코드 · 저장 경합 {@code CLAIM_CONCURRENTLY_CHANGED}
     */
    @Transactional(timeout = 5)
    public Claim settle(long claimId, long expectedVersion, OrderStatus expectedOrderStatus, Action expectedAction, String reason, long adminId) {
        Objects.requireNonNull(expectedOrderStatus, "expectedOrderStatus");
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
        if (order.status() != expectedOrderStatus) {
            log.warn("order settlement refused, order status changed. claimId={}, orderId={}, expected={}, actual={}", claim.id(), order.id(),
                expectedOrderStatus, order.status());
            throw new OrderException(OrderErrorCode.CLAIM_ORDER_SETTLEMENT_ACTION_CHANGED);
        }
        Plan plan = plan(claim, order);
        requireSettleable(claim, order, plan, expectedAction);
        Instant now = clock.instant();
        Claim.Decision decision = new Claim.Decision(reason, adminId, now, claim.failureCode());
        Claim settledClaim = plan.restoresStock()
            ? claim.settleOrderByAdmin(decision, now.plus(cancellationProperties.retry().lease())) : claim.closeUnsettledByAdmin(decision);
        Order settledOrder = settleOrder(claim, order, plan, now);
        Claim saved;
        try {
            saved = claimRepositoryPort.update(settledClaim);
            appendDecision(saved);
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
        log.warn("unsettled claim settled by admin without refund call. claimId={}, claimType={}, orderId={}, paymentId={}, action={}, claimStatus={}, "
            + "orderStatus={} -> {}, adminId={}", claim.id(), claim.type(), order.id(), claim.paymentId(), plan.action(), saved.status(), order.status(),
            settledOrder.status(), adminId);
        return saved;
    }

    /** 잠금 전 읽기 — 없음 → 화면 버전 → 정리 불가 취소 · 반품. 후보가 아니면 주문을 잠그지 않는다 — 잠금은 실제로 바꿀 요청만 잡는다. */
    private Claim loadCandidate(long claimId, long expectedVersion) {
        Claim claim = claimRepositoryPort.findById(claimId).orElseThrow(() -> new OrderException(OrderErrorCode.NOT_FOUND_CLAIM));
        if (!Objects.equals(claim.version(), expectedVersion)) {
            throw new OrderException(OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        }
        if (!claim.isUnsettled()) {
            log.warn("order settlement refused, claim is not an unsettled cancellation or return. claimId={}, type={}, status={}, failureCode={}", claim.id(),
                claim.type(), claim.status(), claim.failureCode());
            throw new OrderException(OrderErrorCode.CLAIM_DECISION_NOT_ALLOWED);
        }
        return claim;
    }

    private Plan plan(Claim claim, Order order) {
        return ClaimOrderSettlementPolicy.plan(claim, order, claimRepositoryPort.findAllByOrderId(order.id()),
            orderPaymentRepositoryPort.findPaidByOrderId(order.id()).orElse(null));
    }

    /** 실행의 막힘 — 데이터 이유(오류 코드 전수) → 화면의 정리 방법 → 재고 복원을 이어 갈 쪽. 미리보기의 {@link #previewBlocker} 와 같은 우선순위다. */
    private void requireSettleable(Claim claim, Order order, Plan plan, Action expectedAction) {
        if (plan.blocker() != null) {
            log.warn("order settlement refused. claimId={}, orderId={}, orderStatus={}, blocker={}", claim.id(), order.id(), order.status(), plan.blocker());
            throw new OrderException(switch (plan.blocker()) {
                case NOT_TARGET -> OrderErrorCode.CLAIM_DECISION_NOT_ALLOWED;
                case ORDER_NOT_SETTLEABLE, OTHER_CANCELLATION_OPEN -> OrderErrorCode.CLAIM_ORDER_SETTLEMENT_NOT_DECIDABLE;
                case REFUND_TOTAL_MISMATCH -> OrderErrorCode.CLAIM_ORDER_SETTLEMENT_REFUND_MISMATCH;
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

    /** 미리보기의 최종 막힘 이유 — 기능 꺼짐 → 데이터 이유 → 자동 처리 꺼짐(판정이 통과했고 재고 복원이 이어질 때만). */
    private ClaimOrderSettlementPreviewInfo.Blocker previewBlocker(Plan plan) {
        if (!settlementProperties.enabled()) {
            return ClaimOrderSettlementPreviewInfo.Blocker.FEATURE_OFF;
        }
        if (plan.blocker() != null) {
            return ClaimOrderSettlementPreviewInfo.Blocker.of(plan.blocker());
        }
        return plan.restoresStock() && !cancellationProperties.paidCancellationOpen() ? ClaimOrderSettlementPreviewInfo.Blocker.AUTO_PROCESSING_OFF : null;
    }

    /** 주문이 없는 클레임의 미리보기 막힘 — 기능 꺼짐 → 정리 대상 아님 → 판정 불가. */
    private ClaimOrderSettlementPreviewInfo.Blocker orderMissingBlocker(Claim claim) {
        if (!settlementProperties.enabled()) {
            return ClaimOrderSettlementPreviewInfo.Blocker.FEATURE_OFF;
        }
        return claim.isUnsettled() ? ClaimOrderSettlementPreviewInfo.Blocker.ORDER_NOT_SETTLEABLE : ClaimOrderSettlementPreviewInfo.Blocker.NOT_TARGET;
    }

    /**
     * 주문 정리 — 판정과 같은 도메인 전이다. 취소는 취소 판정, 반품은 반품 판정(배송 완료 복귀면 지금 시각 · 재접수 유예로 자동 구매 확정 기한을 다시 정한다)이고,
     * 출고 뒤 종결은 주문을 그대로 둔다. 판정 뒤 어긋나면(코드 결함 방어) 저장하지 않고 판정 불가로 거절한다.
     */
    private Order settleOrder(Claim claim, Order order, Plan plan, Instant now) {
        try {
            Order settled;
            if (plan.outcome() != null) {
                settled = order.settleUnsettledCancellation(plan.outcome());
            } else if (plan.returnOutcome() != null) {
                settled = order.settleUnsettledReturn(plan.returnOutcome(), now, autoConfirmationProperties.reapplyGrace());
            } else {
                settled = order;
            }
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

    /**
     * 결정 이력 1행 — 넣고 바로 flush 한다({@link ClaimDecisionHistoryPort#append}). 새 종류가 DB 제약에 막히면 운영 DDL({@code claim-decision-order-settlement.sql})
     * 미적용을 의심한다 — 매핑 없는 500 대신 503 {@code ORDER_077} 로 전부 되돌리고 아이디만 ERROR 로 남긴다(행 값에는 운영자 사유가 있다).
     */
    private void appendDecision(Claim saved) {
        try {
            decisionHistory.append(saved, Kind.ORDER_SETTLEMENT);
        } catch (DataIntegrityViolationException violation) {
            log.error("order settlement decision rejected by a database constraint, operational DDL claim-decision-order-settlement.sql not applied? claimId={}, "
                + "orderId={}", saved.id(), saved.orderId());
            throw new OrderException(OrderErrorCode.CLAIM_ORDER_SETTLEMENT_UNAVAILABLE);
        }
    }

    /** 저장된 클레임의 주문이 없다 — 데이터 이상이라 error 로 남기고 판정 불가로 거절한다. */
    private static OrderException orderMissing(Claim claim) {
        log.error("order settlement refused, claim has no order. claimId={}, orderId={}", claim.id(), claim.orderId());
        return new OrderException(OrderErrorCode.CLAIM_ORDER_SETTLEMENT_NOT_DECIDABLE);
    }
}
