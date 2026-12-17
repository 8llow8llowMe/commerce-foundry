package com.commercefoundry.domainlayer.order.application.service.processor;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.autoConfirmation;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.krw;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.ClaimOrderSettlementPreviewInfo;
import com.commercefoundry.domainlayer.order.application.info.ClaimOrderSettlementPreviewInfo.Blocker;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimDecisionHistoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderPaymentRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimDecisionHistory.Kind;
import com.commercefoundry.domainlayer.order.domain.model.ClaimItem;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Action;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Notice;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderPayment;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusHistory;
import com.commercefoundry.domainlayer.order.domain.model.ReturnRefundPolicy;
import com.commercefoundry.domainlayer.order.domain.model.StatusChangedBy;
import com.commercefoundry.global.properties.ClaimOrderSettlementProperties;
import com.commercefoundry.global.properties.OrderCancellationProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import jakarta.persistence.PessimisticLockException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;

/**
 * 정리 불가 취소 · 반품의 주문 정리 DB 단계 (#695 PR-2 · PR-4) — 실행의 판정 순서(기능 → 잠금 전 읽기 → 주문 → 클레임 잠금 → 버전 재대조 → 화면 주문 상태 → 판정 →
 * 화면 정리 방법 → 스케줄러 게이트), 거절은 저장 0건, 정리 방법별 저장(클레임 · 결정 이력 1행 · 주문 이력), 미리보기의 막힌 이유. 주문은 A(항목 101) 1,000 × 1 ·
 * B(항목 102) 2,000 × 2 · 총액 8,000 이다. 전량 반품은 환불 7,000 + 차감 1,000 이다. 금액 · 아이디는 모두 가짜다.
 */
class ClaimOrderSettlementProcessorTest {
    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final long ORDER_ID = 1L;
    private static final long CLAIM_ID = 50L;
    private static final long PAYMENT_ID = 77L;
    private static final long ADMIN = 9L;
    private static final long VERSION = 4L;
    private static final String REASON = "주문 상태 확인 뒤 정리";
    private static final List<ClaimItem> WHOLE = List.of(new ClaimItem(51, 101L, 1, ClaimItem.Reason.ORDER_MISTAKE),
        new ClaimItem(52, 102L, 2, ClaimItem.Reason.ORDER_MISTAKE));
    private static final List<ClaimItem> PARTIAL = List.of(new ClaimItem(53, 101L, 1, ClaimItem.Reason.ORDER_MISTAKE));
    private static final List<ClaimItem> RETURN_WHOLE = List.of(new ClaimItem(54, 101L, 1, ClaimItem.Reason.CHANGE_OF_MIND),
        new ClaimItem(55, 102L, 2, ClaimItem.Reason.CHANGE_OF_MIND));
    private static final List<ClaimItem> RETURN_PARTIAL = List.of(new ClaimItem(56, 101L, 1, ClaimItem.Reason.CHANGE_OF_MIND));
    private static final Instant DELIVERED_AT = NOW.minus(Duration.ofDays(10));
    /** 출고 뒤 상태 — 주문에 출고 시각을 함께 둔다. */
    private static final Set<OrderStatus> SHIPPED = EnumSet.of(OrderStatus.SHIPPING, OrderStatus.DELIVERED, OrderStatus.PURCHASE_CONFIRMED,
        OrderStatus.RETURN_REQUESTED, OrderStatus.RETURNED);

    private final OrderRepositoryPort orders = mock(OrderRepositoryPort.class);
    private final ClaimRepositoryPort claims = mock(ClaimRepositoryPort.class);
    private final OrderPaymentRepositoryPort payments = mock(OrderPaymentRepositoryPort.class);
    private final ClaimDecisionHistoryPort decisions = mock(ClaimDecisionHistoryPort.class);

    @BeforeEach
    void savesWhatItIsGiven() {
        when(claims.update(any())).thenAnswer(invocation -> {
            Claim claim = invocation.getArgument(0);
            // 승인 기록까지 그대로 싣는다 — 승인된 반품은 승인 기록 없이 만들 수 없다
            return new Claim(claim.id(), claim.orderId(), claim.requestKey(), claim.type(), claim.status(), claim.expectedRefund(), claim.paymentId(),
                claim.attemptCount(), claim.nextAttemptAt(), claim.failureCode(), claim.decision(), claim.approval(), claim.items(), claim.requestedAt(),
                claim.version() + 1);
        });
    }

    private ClaimOrderSettlementProcessor processor(boolean enabled, boolean retryEnabled) {
        OrderCancellationProperties cancellation = new OrderCancellationProperties(false, new OrderCancellationProperties.Retry(retryEnabled,
            Duration.ofMinutes(1), 50, 48, Duration.ofMinutes(1), Duration.ofHours(1), LEASE), true);
        return new ClaimOrderSettlementProcessor(decisions, claims, orders, payments, new SnowflakeIdGenerator(1, 1), cancellation,
            new ClaimOrderSettlementProperties(enabled), autoConfirmation(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private ClaimOrderSettlementProcessor processor() {
        return processor(true, true);
    }

    private static Order order(OrderStatus status) {
        boolean shipped = SHIPPED.contains(status);
        return new Order(ORDER_ID, 7L, status, domesticQuote(quoteLine(9001, 1_000, 1), quoteLine(9002, 2_000, 2)), List.of(101L, 102L), address("KR"), 99L,
            Instant.EPOCH, shipped ? NOW : null, null, Instant.EPOCH, 3L);
    }

    private static Claim unsettled(long refund, List<ClaimItem> items, long version) {
        return new Claim(CLAIM_ID, ORDER_ID, UUID.randomUUID(), Claim.Type.CANCELLATION, Claim.Status.RESTORATION_FAILED, krw(refund), PAYMENT_ID, 1, null,
            Claim.ORDER_STATUS_UNEXPECTED, items, NOW, version);
    }

    /** 반품 주문 — 출고 · 배송 완료 시각이 있다. */
    private static Order deliveredOrder(OrderStatus status) {
        return new Order(ORDER_ID, 7L, status, domesticQuote(quoteLine(9001, 1_000, 1), quoteLine(9002, 2_000, 2)), List.of(101L, 102L), address("KR"), 99L,
            Instant.EPOCH, DELIVERED_AT.minus(Duration.ofDays(2)), DELIVERED_AT, Instant.EPOCH, 3L);
    }

    private static Claim unsettledReturn(long refund, long deduction, boolean restock, List<ClaimItem> items, String failureCode, long version) {
        return new Claim(CLAIM_ID, ORDER_ID, UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.RESTORATION_FAILED, krw(refund), PAYMENT_ID, 0, null, failureCode,
            null, new Claim.ReturnApproval(ReturnRefundPolicy.Fault.CUSTOMER, restock, krw(deduction), ADMIN, NOW.minus(Duration.ofDays(1))), items, NOW, version);
    }

    /** 반품 — 잠금 전 · 잠금 뒤 같은 클레임 · 주문을 읽고, 같은 주문의 클레임은 이 반품과 {@code others} 다. */
    private Claim storedReturn(OrderStatus status, long refund, long deduction, boolean restock, List<ClaimItem> items, Claim... others) {
        Claim claim = unsettledReturn(refund, deduction, restock, items, Claim.ORDER_STATUS_UNEXPECTED, VERSION);
        Order order = deliveredOrder(status);
        doReturn(Optional.of(claim)).when(claims).findById(CLAIM_ID);
        doReturn(Optional.of(claim)).when(claims).findByIdForUpdate(CLAIM_ID);
        doReturn(Optional.of(order)).when(orders).findById(ORDER_ID);
        doReturn(Optional.of(order)).when(orders).findByIdForUpdate(ORDER_ID);
        doReturn(java.util.stream.Stream.concat(java.util.stream.Stream.of(claim), java.util.stream.Stream.of(others)).toList()).when(claims)
            .findAllByOrderId(ORDER_ID);
        doReturn(Optional.of(payment())).when(payments).findPaidByOrderId(ORDER_ID);
        return claim;
    }

    private static OrderPayment payment() {
        return new OrderPayment(5L, ORDER_ID, PAYMENT_ID, 7L, krw(8_000), NOW, OrderPayment.Result.PAID, 99L, UUID.randomUUID(), null, null, null);
    }

    /** 잠금 전 · 잠금 뒤 같은 클레임 · 주문을 읽고, 같은 주문의 클레임은 이 클레임 하나다. */
    private Claim stored(OrderStatus status, long refund, List<ClaimItem> items) {
        Claim claim = unsettled(refund, items, VERSION);
        Order order = order(status);
        // doReturn — 앞 단계에서 예외로 바꾼 스텁을 부르지 않고 다시 스텁한다
        doReturn(Optional.of(claim)).when(claims).findById(CLAIM_ID);
        doReturn(Optional.of(claim)).when(claims).findByIdForUpdate(CLAIM_ID);
        doReturn(Optional.of(order)).when(orders).findById(ORDER_ID);
        doReturn(Optional.of(order)).when(orders).findByIdForUpdate(ORDER_ID);
        doReturn(List.of(claim)).when(claims).findAllByOrderId(ORDER_ID);
        doReturn(Optional.of(payment())).when(payments).findPaidByOrderId(ORDER_ID);
        return claim;
    }

    private static void assertCode(Runnable call, OrderErrorCode code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(OrderException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo(code));
    }

    private void assertNothingWritten() {
        verify(claims, never()).update(any());
        verify(decisions, never()).append(any(), any());
        verify(orders, never()).saveStatusChange(any(), any());
    }

    @Test
    @DisplayName("전 수량 취소 · 결제 완료 — 주문 → 클레임 순서로 잠그고, 클레임 REFUNDED(lease) · 결정 이력 1행 · 주문 취소 완료 + ADMIN 이력 1행(결제 완료 → 취소 완료)이다")
    void cancelOrder() {
        stored(OrderStatus.PAID, 8_000, WHOLE);

        Claim saved = processor().settle(CLAIM_ID, VERSION, OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN);

        InOrder order = inOrder(claims, orders, decisions);
        order.verify(claims).findById(CLAIM_ID);
        order.verify(orders).findByIdForUpdate(ORDER_ID);
        order.verify(claims).findByIdForUpdate(CLAIM_ID);
        order.verify(claims).update(any());
        order.verify(decisions).append(saved, Kind.ORDER_SETTLEMENT);
        order.verify(orders).saveStatusChange(any(), any());
        assertThat(saved.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(saved.nextAttemptAt()).isEqualTo(NOW.plus(LEASE));
        assertThat(saved.attemptCount()).isZero();
        assertThat(saved.failureCode()).isNull();
        assertThat(saved.decision()).isEqualTo(new Claim.Decision(REASON, ADMIN, NOW, Claim.ORDER_STATUS_UNEXPECTED));
        assertThat(saved.version()).isEqualTo(VERSION + 1);
        ArgumentCaptor<Order> settled = ArgumentCaptor.forClass(Order.class);
        ArgumentCaptor<OrderStatusHistory> history = ArgumentCaptor.forClass(OrderStatusHistory.class);
        verify(orders).saveStatusChange(settled.capture(), history.capture());
        assertThat(settled.getValue().status()).isEqualTo(OrderStatus.CANCELED);
        assertThat(List.<Object>of(history.getValue().fromStatus(), history.getValue().toStatus(), history.getValue().changedByType(),
            history.getValue().changedById(), history.getValue().reason()))
            .containsExactly(OrderStatus.PAID, OrderStatus.CANCELED, StatusChangedBy.ADMIN, ADMIN, REASON);
        verify(decisions, times(1)).append(any(), any());
    }

    @Test
    @DisplayName("취소 요청 · 일부 수량 — 결제 완료로 돌아가고(ADMIN 이력) 클레임은 REFUNDED 다")
    void resumeOrder() {
        stored(OrderStatus.CANCEL_REQUESTED, 1_000, PARTIAL);

        Claim saved = processor().settle(CLAIM_ID, VERSION, OrderStatus.CANCEL_REQUESTED, Action.RESUME_ORDER, REASON, ADMIN);

        assertThat(saved.status()).isEqualTo(Claim.Status.REFUNDED);
        ArgumentCaptor<OrderStatusHistory> history = ArgumentCaptor.forClass(OrderStatusHistory.class);
        verify(orders).saveStatusChange(any(), history.capture());
        assertThat(List.of(history.getValue().fromStatus(), history.getValue().toStatus())).containsExactly(OrderStatus.CANCEL_REQUESTED, OrderStatus.PAID);
    }

    @Test
    @DisplayName("결제 완료 · 일부 수량 — 주문은 그대로(이력 없음)이고 클레임은 REFUNDED · 결정 이력 1행이다")
    void keepOrder() {
        stored(OrderStatus.PAID, 1_000, PARTIAL);

        Claim saved = processor().settle(CLAIM_ID, VERSION, OrderStatus.PAID, Action.KEEP_ORDER, REASON, ADMIN);

        assertThat(saved.status()).isEqualTo(Claim.Status.REFUNDED);
        verify(orders, never()).saveStatusChange(any(), any());
        verify(decisions).append(saved, Kind.ORDER_SETTLEMENT);
    }

    @Test
    @DisplayName("출고 뒤 — 클레임은 복원 없이 COMPLETED, 주문은 그대로다. 재고 복원이 이어지지 않으므로 재시도 스케줄러가 꺼져 있어도 된다")
    void closeWithoutRestock() {
        stored(OrderStatus.DELIVERED, 8_000, WHOLE);

        Claim saved = processor(true, false).settle(CLAIM_ID, VERSION, OrderStatus.DELIVERED, Action.CLOSE_WITHOUT_RESTOCK, REASON, ADMIN);

        assertThat(saved.status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(saved.nextAttemptAt()).isNull();
        assertThat(saved.failureCode()).isNull();
        assertThat(saved.decision().previousFailureCode()).isEqualTo(Claim.ORDER_STATUS_UNEXPECTED);
        verify(decisions, times(1)).append(saved, Kind.ORDER_SETTLEMENT);
        verify(orders, never()).saveStatusChange(any(), any());
    }

    @Test
    @DisplayName("기능이 꺼져 있으면 아무것도 읽지 않고 503 ORDER_077 이다")
    void featureOff() {
        stored(OrderStatus.PAID, 8_000, WHOLE);

        assertCode(() -> processor(false, true).settle(CLAIM_ID, VERSION, OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN),
            OrderErrorCode.CLAIM_ORDER_SETTLEMENT_UNAVAILABLE);
        verifyNoInteractions(claims, orders, payments, decisions);
    }

    @Test
    @DisplayName("잠금 전 — 없음 404 · 화면 버전 다름 409 037 · 정리 불가 취소가 아님 409 041 이고, 주문을 잠그지 않는다")
    void refusedBeforeLock() {
        when(claims.findById(CLAIM_ID)).thenReturn(Optional.empty());
        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN), OrderErrorCode.NOT_FOUND_CLAIM);

        stored(OrderStatus.PAID, 8_000, WHOLE);
        assertCode(() -> processor().settle(CLAIM_ID, VERSION + 1, OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN), OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);

        Claim restorationRejected = new Claim(CLAIM_ID, ORDER_ID, UUID.randomUUID(), Claim.Type.CANCELLATION, Claim.Status.RESTORATION_FAILED, krw(8_000),
            PAYMENT_ID, 1, null, "PRODUCT_028", WHOLE, NOW, VERSION);
        when(claims.findById(CLAIM_ID)).thenReturn(Optional.of(restorationRejected));
        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN), OrderErrorCode.CLAIM_DECISION_NOT_ALLOWED);

        verify(orders, never()).findByIdForUpdate(anyLong());
        verify(claims, never()).findByIdForUpdate(anyLong());
        assertNothingWritten();
    }

    @Test
    @DisplayName("주문 · 클레임 잠금에서 지면 409 ORDER_037 이고 저장하지 않는다")
    void lockLoss() {
        stored(OrderStatus.PAID, 8_000, WHOLE);
        doThrow(new CannotAcquireLockException("nowait")).when(orders).findByIdForUpdate(ORDER_ID);
        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN), OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        verify(claims, never()).findByIdForUpdate(anyLong());

        stored(OrderStatus.PAID, 8_000, WHOLE);
        doThrow(new PessimisticLockException("nowait")).when(claims).findByIdForUpdate(CLAIM_ID);
        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN), OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);

        verify(claims, never()).findAllByOrderId(anyLong());
        assertNothingWritten();
    }

    @Test
    @DisplayName("잠근 클레임의 버전이 화면 버전과 다르면 409 ORDER_037 이고 판정 · 저장하지 않는다")
    void lockedVersionRecheck() {
        stored(OrderStatus.PAID, 8_000, WHOLE);
        when(claims.findByIdForUpdate(CLAIM_ID)).thenReturn(Optional.of(unsettled(8_000, WHOLE, VERSION + 1)));

        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN), OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        verify(claims, never()).findAllByOrderId(anyLong());
        assertNothingWritten();
    }

    @Test
    @DisplayName("판정 불가(상품 준비중 일부 수량) · 다른 열린 취소는 409 ORDER_074 이고 저장 0건이다")
    void notDecidable() {
        stored(OrderStatus.PREPARING, 1_000, PARTIAL);
        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.PREPARING, Action.KEEP_ORDER, REASON, ADMIN), OrderErrorCode.CLAIM_ORDER_SETTLEMENT_NOT_DECIDABLE);

        Claim claim = stored(OrderStatus.PAID, 1_000, PARTIAL);
        Claim open = new Claim(60L, ORDER_ID, UUID.randomUUID(), Claim.Type.CANCELLATION, Claim.Status.REQUESTED, krw(7_000), PAYMENT_ID, 0, NOW, null,
            List.of(new ClaimItem(61, 102L, 2, ClaimItem.Reason.ORDER_MISTAKE)), NOW, 1L);
        when(claims.findAllByOrderId(ORDER_ID)).thenReturn(List.of(open, claim));
        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.PAID, Action.KEEP_ORDER, REASON, ADMIN), OrderErrorCode.CLAIM_ORDER_SETTLEMENT_NOT_DECIDABLE);

        assertNothingWritten();
    }

    @Test
    @DisplayName("환불 합계가 맞지 않으면(결제 기록 없음 · 금액 불일치) 409 ORDER_075 이고 저장 0건이다 — 출고 뒤 종결에도 같다")
    void refundTotalMismatchWritesNothing() {
        stored(OrderStatus.PAID, 8_000, WHOLE);
        when(payments.findPaidByOrderId(ORDER_ID)).thenReturn(Optional.empty());
        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN), OrderErrorCode.CLAIM_ORDER_SETTLEMENT_REFUND_MISMATCH);

        stored(OrderStatus.DELIVERED, 1_500, PARTIAL);
        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.DELIVERED, Action.CLOSE_WITHOUT_RESTOCK, REASON, ADMIN),
            OrderErrorCode.CLAIM_ORDER_SETTLEMENT_REFUND_MISMATCH);

        assertNothingWritten();
    }

    @Test
    @DisplayName("서버 판정이 화면의 정리 방법과 다르면 409 ORDER_076 이고 저장 0건이다")
    void expectedActionMismatch() {
        stored(OrderStatus.PAID, 8_000, WHOLE);

        for (Action other : List.of(Action.KEEP_ORDER, Action.RESUME_ORDER, Action.CLOSE_WITHOUT_RESTOCK)) {
            assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.PAID, other, REASON, ADMIN), OrderErrorCode.CLAIM_ORDER_SETTLEMENT_ACTION_CHANGED);
        }
        assertNothingWritten();
    }

    @Test
    @DisplayName("잠근 주문의 상태가 화면에서 본 주문 상태와 다르면 같은 정리 방법 이름이어도 409 ORDER_076 이고 판정 · 저장하지 않는다")
    void expectedOrderStatusMismatch() {
        stored(OrderStatus.PAID, 8_000, WHOLE);

        // 화면은 취소 요청을 봤고 지금은 결제 완료다 — 전 수량이면 둘 다 CANCEL_ORDER 라 정리 방법만으로는 가르지 못한다
        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.CANCEL_REQUESTED, Action.CANCEL_ORDER, REASON, ADMIN),
            OrderErrorCode.CLAIM_ORDER_SETTLEMENT_ACTION_CHANGED);
        InOrder order = inOrder(orders, claims);
        order.verify(orders).findByIdForUpdate(ORDER_ID);
        order.verify(claims).findByIdForUpdate(CLAIM_ID);
        verify(claims, never()).findAllByOrderId(anyLong());
        assertNothingWritten();
    }

    @Test
    @DisplayName("결정 이력 저장이 DB 제약에 막히면(운영 DDL 미적용 의심) 매핑 없는 500 이 아니라 503 ORDER_077 이고 주문은 저장하지 않는다")
    void decisionConstraintViolationIsUnavailable() {
        stored(OrderStatus.PAID, 8_000, WHOLE);
        doThrow(new DataIntegrityViolationException("claim_decision_kind_check")).when(decisions).append(any(), any());

        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN),
            OrderErrorCode.CLAIM_ORDER_SETTLEMENT_UNAVAILABLE);
        verify(claims).update(any());
        verify(orders, never()).saveStatusChange(any(), any());
    }

    @Test
    @DisplayName("재고 복원이 이어지는 정리인데 재시도 스케줄러가 꺼져 있으면 503 ORDER_040 이고 저장 0건이다")
    void restoringActionRequiresRetryScheduler() {
        stored(OrderStatus.PAID, 8_000, WHOLE);

        assertCode(() -> processor(true, false).settle(CLAIM_ID, VERSION, OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN), OrderErrorCode.CLAIM_RETRY_UNAVAILABLE);
        assertNothingWritten();
    }

    @Test
    @DisplayName("저장의 낙관적 락에서 지면 409 ORDER_037 이다")
    void optimisticLockLoss() {
        stored(OrderStatus.PAID, 8_000, WHOLE);
        doThrow(new OptimisticLockingFailureException("stale")).when(claims).update(any());

        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN), OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        verify(decisions, never()).append(any(), any());
        verify(orders, never()).saveStatusChange(any(), any());
    }

    @Test
    @DisplayName("주문이 없으면 판정 불가 409 ORDER_074 다")
    void orderMissingOnSettle() {
        stored(OrderStatus.PAID, 8_000, WHOLE);
        when(orders.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.empty());

        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN), OrderErrorCode.CLAIM_ORDER_SETTLEMENT_NOT_DECIDABLE);
        assertNothingWritten();
    }

    @Test
    @DisplayName("미리보기 — 잠그지 않고 쓰지 않으며 실행과 같은 판정 · 돈 대조 · 안내를 싣는다")
    void previewSettleable() {
        stored(OrderStatus.CANCEL_REQUESTED, 1_000, PARTIAL);

        ClaimOrderSettlementPreviewInfo info = processor().preview(CLAIM_ID);

        assertThat(info.settleable()).isTrue();
        assertThat(List.<Object>of(info.claimId(), info.orderId(), info.version(), info.action(), info.orderStatus(), info.nextOrderStatus(), info.restoresStock()))
            .containsExactly(CLAIM_ID, ORDER_ID, VERSION, Action.RESUME_ORDER, OrderStatus.CANCEL_REQUESTED, OrderStatus.PAID, true);
        assertThat(info.refundCheck()).isEqualTo(new ClaimOrderSettlementPolicy.RefundCheck(krw(8_000), krw(1_000), null, krw(1_000), true));
        assertThat(info.notices()).containsExactly(Notice.REMAINING_QUANTITY_SHIPS);
        verify(orders, never()).findByIdForUpdate(anyLong());
        verify(claims, never()).findByIdForUpdate(anyLong());
        assertNothingWritten();
    }

    @Test
    @DisplayName("미리보기 — 기능 꺼짐은 늘 먼저 보이고, 재시도 스케줄러 꺼짐은 재고 복원이 이어지는 판정에만 붙는다. 정리 방법은 참고용으로 남는다")
    void previewConfigurationBlockers() {
        stored(OrderStatus.PAID, 8_000, WHOLE);
        ClaimOrderSettlementPreviewInfo off = processor(false, true).preview(CLAIM_ID);
        ClaimOrderSettlementPreviewInfo noScheduler = processor(true, false).preview(CLAIM_ID);

        assertThat(off.blocker()).isEqualTo(Blocker.FEATURE_OFF);
        assertThat(off.action()).isEqualTo(Action.CANCEL_ORDER);
        assertThat(noScheduler.blocker()).isEqualTo(Blocker.AUTO_PROCESSING_OFF);
        assertThat(noScheduler.settleable()).isFalse();

        stored(OrderStatus.SHIPPING, 8_000, WHOLE);
        assertThat(processor(true, false).preview(CLAIM_ID).blocker()).as("출고 뒤 종결은 복원이 없어 스케줄러를 보지 않는다").isNull();

        stored(OrderStatus.PREPARING, 1_000, PARTIAL);
        assertThat(processor(true, false).preview(CLAIM_ID).blocker()).as("데이터 이유가 먼저다").isEqualTo(Blocker.ORDER_NOT_SETTLEABLE);
        assertThat(processor(false, false).preview(CLAIM_ID).blocker()).as("기능 꺼짐은 늘 먼저다").isEqualTo(Blocker.FEATURE_OFF);
    }

    @Test
    @DisplayName("미리보기 — 대상이 아니어도 정상 반환하고(기능 꺼짐이 먼저), 클레임이 없으면 404, 주문이 없으면 대상 아님 · 판정 불가다")
    void previewEdgeCases() {
        Claim requested = new Claim(CLAIM_ID, ORDER_ID, UUID.randomUUID(), Claim.Type.CANCELLATION, Claim.Status.REQUESTED, krw(8_000), PAYMENT_ID, 0, NOW,
            null, WHOLE, NOW, VERSION);
        stored(OrderStatus.CANCEL_REQUESTED, 8_000, WHOLE);
        when(claims.findById(CLAIM_ID)).thenReturn(Optional.of(requested));
        assertThat(processor().preview(CLAIM_ID).blocker()).isEqualTo(Blocker.NOT_TARGET);
        assertThat(processor(false, true).preview(CLAIM_ID).blocker()).as("기능 꺼짐 × 대상 아님 — 기능 꺼짐이 먼저").isEqualTo(Blocker.FEATURE_OFF);
        when(orders.findById(ORDER_ID)).thenReturn(Optional.empty());
        assertThat(processor().preview(CLAIM_ID).blocker()).as("주문 없음 × 대상 아님 — 대상 아님이 먼저").isEqualTo(Blocker.NOT_TARGET);
        assertThat(processor(false, true).preview(CLAIM_ID).blocker()).as("주문 없음 × 기능 꺼짐").isEqualTo(Blocker.FEATURE_OFF);

        stored(OrderStatus.PAID, 8_000, WHOLE);
        when(orders.findById(ORDER_ID)).thenReturn(Optional.empty());
        ClaimOrderSettlementPreviewInfo missingOrder = processor().preview(CLAIM_ID);
        assertThat(missingOrder.blocker()).isEqualTo(Blocker.ORDER_NOT_SETTLEABLE);
        assertThat(missingOrder.orderStatus()).isNull();
        assertThat(missingOrder.action()).isNull();
        assertThat(missingOrder.refundCheck()).isEqualTo(ClaimOrderSettlementPolicy.RefundCheck.notChecked());

        when(claims.findById(CLAIM_ID)).thenReturn(Optional.empty());
        assertCode(() -> processor().preview(CLAIM_ID), OrderErrorCode.NOT_FOUND_CLAIM);
        assertNothingWritten();
    }

    // ---- 반품 (#695 PR-4) ----

    @Test
    @DisplayName("반품 · 배송 완료 · 전 수량 · 재고로 되돌림 — 클레임 REFUNDED(lease) · 결정 이력 1행 · 주문 반품 완료 + ADMIN 이력 1행(배송 완료 → 반품 완료)이다")
    void completeReturnRestocks() {
        storedReturn(OrderStatus.DELIVERED, 7_000, 1_000, true, RETURN_WHOLE);

        Claim saved = processor().settle(CLAIM_ID, VERSION, OrderStatus.DELIVERED, Action.COMPLETE_RETURN, REASON, ADMIN);

        assertThat(saved.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(saved.type()).isEqualTo(Claim.Type.RETURN);
        assertThat(saved.nextAttemptAt()).isEqualTo(NOW.plus(LEASE));
        assertThat(saved.approval().restock()).isTrue();
        assertThat(saved.decision()).isEqualTo(new Claim.Decision(REASON, ADMIN, NOW, Claim.ORDER_STATUS_UNEXPECTED));
        verify(decisions, times(1)).append(saved, Kind.ORDER_SETTLEMENT);
        ArgumentCaptor<Order> settled = ArgumentCaptor.forClass(Order.class);
        ArgumentCaptor<OrderStatusHistory> history = ArgumentCaptor.forClass(OrderStatusHistory.class);
        verify(orders).saveStatusChange(settled.capture(), history.capture());
        assertThat(settled.getValue().status()).isEqualTo(OrderStatus.RETURNED);
        assertThat(settled.getValue().deliveredAt()).isEqualTo(DELIVERED_AT);
        assertThat(List.<Object>of(history.getValue().fromStatus(), history.getValue().toStatus(), history.getValue().changedByType()))
            .containsExactly(OrderStatus.DELIVERED, OrderStatus.RETURNED, StatusChangedBy.ADMIN);
    }

    @Test
    @DisplayName("반품 · 반품 요청 · 일부 수량 · 재고로 되돌리지 않음 — 클레임 COMPLETED, 주문은 배송 완료로 돌아가 정상 반품 정리와 같은 자동 구매 확정 기한을 받는다. 스케줄러가 꺼져 있어도 된다")
    void resumeDeliveredWithoutRestock() {
        storedReturn(OrderStatus.RETURN_REQUESTED, 1_000, 0, false, RETURN_PARTIAL);

        Claim saved = processor(true, false).settle(CLAIM_ID, VERSION, OrderStatus.RETURN_REQUESTED, Action.RESUME_DELIVERED, REASON, ADMIN);

        assertThat(saved.status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(saved.nextAttemptAt()).isNull();
        assertThat(saved.failureCode()).isNull();
        assertThat(saved.decision().previousFailureCode()).isEqualTo(Claim.ORDER_STATUS_UNEXPECTED);
        ArgumentCaptor<Order> settled = ArgumentCaptor.forClass(Order.class);
        verify(orders).saveStatusChange(settled.capture(), any());
        assertThat(settled.getValue().status()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(settled.getValue().autoConfirmDueAt()).isEqualTo(autoConfirmation().reapplyGrace().dueAt(DELIVERED_AT, NOW))
            .isEqualTo(deliveredOrder(OrderStatus.RETURN_REQUESTED).settleReturn(ReturnRefundPolicy.ReturnOutcome.DELIVERED, NOW,
                autoConfirmation().reapplyGrace()).autoConfirmDueAt());
        verify(decisions, times(1)).append(saved, Kind.ORDER_SETTLEMENT);
    }

    @Test
    @DisplayName("반품 · 구매 확정 · 전 수량 — 주문은 그대로(이력 없음)이고 클레임은 승인 기록대로 REFUNDED 다")
    void keepPurchaseConfirmedOrder() {
        storedReturn(OrderStatus.PURCHASE_CONFIRMED, 7_000, 1_000, true, RETURN_WHOLE);

        Claim saved = processor().settle(CLAIM_ID, VERSION, OrderStatus.PURCHASE_CONFIRMED, Action.KEEP_ORDER, REASON, ADMIN);

        assertThat(saved.status()).isEqualTo(Claim.Status.REFUNDED);
        verify(orders, never()).saveStatusChange(any(), any());
        verify(decisions).append(saved, Kind.ORDER_SETTLEMENT);
    }

    @Test
    @DisplayName("반품 · 반품 요청 + 같은 주문의 다른 반품 진행 중 — 주문은 그대로(이력 없음)이고 클레임은 승인 기록대로 REFUNDED 다. 안내는 실행 대조에 들지 않는다")
    void keepReturnRequestedWithOtherOpenReturn() {
        Claim open = new Claim(60L, ORDER_ID, UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REQUESTED, null,
            List.of(new ClaimItem(61, 102L, 1, ClaimItem.Reason.CHANGE_OF_MIND)), NOW, 1L);
        storedReturn(OrderStatus.RETURN_REQUESTED, 1_000, 0, true, RETURN_PARTIAL, open);

        ClaimOrderSettlementPreviewInfo preview = processor().preview(CLAIM_ID);
        assertThat(List.<Object>of(preview.action(), preview.nextOrderStatus(), preview.restoresStock()))
            .containsExactly(Action.KEEP_ORDER, OrderStatus.RETURN_REQUESTED, true);
        assertThat(preview.notices()).containsExactly(Notice.MANUAL_RESTOCK_CHECK, Notice.OTHER_RETURN_OPEN);

        Claim saved = processor().settle(CLAIM_ID, VERSION, OrderStatus.RETURN_REQUESTED, Action.KEEP_ORDER, REASON, ADMIN);

        assertThat(saved.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(saved.nextAttemptAt()).isEqualTo(NOW.plus(LEASE));
        assertThat(saved.decision()).isEqualTo(new Claim.Decision(REASON, ADMIN, NOW, Claim.ORDER_STATUS_UNEXPECTED));
        verify(orders, never()).saveStatusChange(any(), any());
        verify(decisions, times(1)).append(saved, Kind.ORDER_SETTLEMENT);
    }

    @Test
    @DisplayName("반품 — 재시도 스케줄러 꺼짐 503 ORDER_040 은 재고로 되돌리는 반품에만 막고, 저장 0건이다")
    void returnSchedulerGateOnlyWhenRestocking() {
        storedReturn(OrderStatus.DELIVERED, 7_000, 1_000, true, RETURN_WHOLE);
        assertCode(() -> processor(true, false).settle(CLAIM_ID, VERSION, OrderStatus.DELIVERED, Action.COMPLETE_RETURN, REASON, ADMIN),
            OrderErrorCode.CLAIM_RETRY_UNAVAILABLE);
        assertThat(processor(true, false).preview(CLAIM_ID).blocker()).isEqualTo(Blocker.AUTO_PROCESSING_OFF);
        assertNothingWritten();

        storedReturn(OrderStatus.DELIVERED, 7_000, 1_000, false, RETURN_WHOLE);
        assertThat(processor(true, false).preview(CLAIM_ID).blocker()).isNull();
        assertThat(processor(true, false).settle(CLAIM_ID, VERSION, OrderStatus.DELIVERED, Action.COMPLETE_RETURN, REASON, ADMIN).status())
            .isEqualTo(Claim.Status.COMPLETED);
    }

    @Test
    @DisplayName("반품 — 배송 완료 + 열린 반품은 409 ORDER_074, 화면의 정리 방법 · 주문 상태가 다르면 409 ORDER_076, 다른 복원 실패 반품은 409 ORDER_041 이고 저장 0건이다")
    void returnRefusals() {
        Claim open = new Claim(60L, ORDER_ID, UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REQUESTED, null,
            List.of(new ClaimItem(61, 102L, 1, ClaimItem.Reason.CHANGE_OF_MIND)), NOW, 1L);
        storedReturn(OrderStatus.DELIVERED, 1_000, 0, true, RETURN_PARTIAL, open);
        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.DELIVERED, Action.KEEP_ORDER, REASON, ADMIN),
            OrderErrorCode.CLAIM_ORDER_SETTLEMENT_NOT_DECIDABLE);

        storedReturn(OrderStatus.DELIVERED, 7_000, 1_000, true, RETURN_WHOLE);
        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.DELIVERED, Action.KEEP_ORDER, REASON, ADMIN),
            OrderErrorCode.CLAIM_ORDER_SETTLEMENT_ACTION_CHANGED);
        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.RETURN_REQUESTED, Action.COMPLETE_RETURN, REASON, ADMIN),
            OrderErrorCode.CLAIM_ORDER_SETTLEMENT_ACTION_CHANGED);

        storedReturn(OrderStatus.DELIVERED, 8_000, 1_000, true, RETURN_WHOLE);
        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.DELIVERED, Action.COMPLETE_RETURN, REASON, ADMIN),
            OrderErrorCode.CLAIM_ORDER_SETTLEMENT_REFUND_MISMATCH);

        doReturn(Optional.of(unsettledReturn(7_000, 1_000, true, RETURN_WHOLE, "PRODUCT_028", VERSION))).when(claims).findById(CLAIM_ID);
        assertCode(() -> processor().settle(CLAIM_ID, VERSION, OrderStatus.DELIVERED, Action.COMPLETE_RETURN, REASON, ADMIN),
            OrderErrorCode.CLAIM_DECISION_NOT_ALLOWED);
        assertNothingWritten();
    }

    @Test
    @DisplayName("반품 미리보기 — 판정 · 돈 대조(차감액 칸) · 안내를 싣고, 주문이 없으면 판정 불가다")
    void previewReturn() {
        storedReturn(OrderStatus.PURCHASE_CONFIRMED, 7_000, 1_000, false, RETURN_WHOLE);

        ClaimOrderSettlementPreviewInfo info = processor().preview(CLAIM_ID);

        assertThat(List.<Object>of(info.action(), info.orderStatus(), info.nextOrderStatus(), info.restoresStock()))
            .containsExactly(Action.KEEP_ORDER, OrderStatus.PURCHASE_CONFIRMED, OrderStatus.PURCHASE_CONFIRMED, false);
        assertThat(info.refundCheck()).isEqualTo(new ClaimOrderSettlementPolicy.RefundCheck(krw(8_000), krw(7_000), krw(1_000), krw(7_000), true));
        assertThat(info.notices()).containsExactly(Notice.RETURN_NOT_RESTOCKED, Notice.PURCHASE_CONFIRMED_KEPT);
        when(orders.findById(ORDER_ID)).thenReturn(Optional.empty());
        assertThat(processor().preview(CLAIM_ID).blocker()).isEqualTo(Blocker.ORDER_NOT_SETTLEABLE);
        assertNothingWritten();
    }
}
