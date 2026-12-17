package com.commercefoundry.domainlayer.order.domain.model;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.krw;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Action;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Blocker;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Notice;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Plan;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.shared.commerce.ShippingScope;
import java.time.Instant;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 정리 불가 취소 · 반품의 주문 정리 판정 (#695 PR-2 · PR-4) — 주문 상태 × 클레임 전부로 다시 한 취소 · 반품 판정의 전수 표, 출고 시각, 다른 열린 취소 · 반품,
 * 수량 데이터 이상, 돈 대조 검사. 주문은 A(항목 11) 1,000 × 1 · B(항목 12) 2,000 × 2 · 배송비 3,000 · 총액 8,000 이다 — 전체 취소 8,000, A 만 1,000,
 * A 뒤 B 전부 7,000. 변심 반품도 같은 금액이다(전량 8,000 = 환불 7,000 + 차감 1,000). 값은 모두 가짜다.
 */
class ClaimOrderSettlementPolicyTest {

    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");
    private static final long ORDER_ID = 1;
    private static final long PAYMENT_ID = 77;
    private static final Set<OrderStatus> SHIPPED = EnumSet.of(OrderStatus.SHIPPING, OrderStatus.DELIVERED, OrderStatus.PURCHASE_CONFIRMED,
        OrderStatus.RETURN_REQUESTED, OrderStatus.RETURNED);

    private static final List<ClaimItem> PARTIAL = List.of(new ClaimItem(30, 11, 1, ClaimItem.Reason.OTHER));
    private static final List<ClaimItem> REMAINDER = List.of(new ClaimItem(31, 12, 2, ClaimItem.Reason.OTHER));
    private static final List<ClaimItem> WHOLE = List.of(new ClaimItem(32, 11, 1, ClaimItem.Reason.OTHER), new ClaimItem(33, 12, 2, ClaimItem.Reason.OTHER));
    private static final List<ClaimItem> RETURN_PARTIAL = List.of(new ClaimItem(40, 11, 1, ClaimItem.Reason.DEFECTIVE));
    private static final List<ClaimItem> RETURN_REMAINDER = List.of(new ClaimItem(41, 12, 2, ClaimItem.Reason.CHANGE_OF_MIND));
    private static final List<ClaimItem> RETURN_WHOLE = List.of(new ClaimItem(42, 11, 1, ClaimItem.Reason.DEFECTIVE),
        new ClaimItem(43, 12, 2, ClaimItem.Reason.CHANGE_OF_MIND));

    /** 출고 뒤 상태는 출고 시각이 있고, 그 밖은 없다. */
    private static Order order(OrderStatus status) {
        return order(status, SHIPPED.contains(status) ? NOW : null);
    }

    private static Order order(OrderStatus status, Instant shippedAt) {
        return order(status, shippedAt, null);
    }

    private static Order order(OrderStatus status, Instant shippedAt, Instant deliveredAt) {
        return order(domesticQuote(quoteLine(101, 1_000, 1), quoteLine(102, 2_000, 2)), "KR", status, shippedAt, deliveredAt);
    }

    /** 주문 항목 아이디는 줄 순서로 11, 12 다. */
    private static Order order(OrderQuote quote, String country, OrderStatus status, Instant shippedAt, Instant deliveredAt) {
        Order placed = Order.place(ORDER_ID, 7, quote, new AtomicLong(10)::incrementAndGet, address(country), 99, NOW);
        return new Order(ORDER_ID, 7, status, placed.quote(), placed.itemIds(), placed.shippingAddress(), 99, placed.paymentDueAt(), shippedAt, deliveredAt,
            NOW, 3L);
    }

    private static Claim cancellation(long id, Claim.Status status, String failureCode, long refund, List<ClaimItem> items) {
        return cancellation(id, status, failureCode, krw(refund), PAYMENT_ID, items);
    }

    private static Claim cancellation(long id, Claim.Status status, String failureCode, Money refund, long paymentId, List<ClaimItem> items) {
        return new Claim(id, ORDER_ID, UUID.randomUUID(), Claim.Type.CANCELLATION, status, refund, paymentId, 0,
            Claim.Type.CANCELLATION.isAwaitingAttempt(status) ? NOW : null, failureCode, items, NOW, 4L);
    }

    private static Claim unsettled(long refund, List<ClaimItem> items) {
        return cancellation(2, Claim.Status.RESTORATION_FAILED, Claim.ORDER_STATUS_UNEXPECTED, refund, items);
    }

    /** 반품 클레임 — 승인 전 · 거절이면 결제 아이디 · 승인 기록이 없고, 그 밖이면 승인 기록(고객 귀책, 재고로 되돌림 · 차감액)을 싣는다. */
    private static Claim returnClaim(long id, Claim.Status status, String failureCode, long refund, long deduction, boolean restock, long paymentId,
        List<ClaimItem> items) {
        if (status == Claim.Status.REQUESTED || status == Claim.Status.REJECTED) {
            return new Claim(id, ORDER_ID, UUID.randomUUID(), Claim.Type.RETURN, status, null, items, NOW, 4L);
        }
        return new Claim(id, ORDER_ID, UUID.randomUUID(), Claim.Type.RETURN, status, krw(refund), paymentId, 0, Claim.Type.RETURN.isAwaitingAttempt(status) ? NOW : null,
            failureCode, null, new Claim.ReturnApproval(ReturnRefundPolicy.Fault.CUSTOMER, restock, krw(deduction), 9, NOW), items, NOW, 4L);
    }

    private static Claim returnClaim(long id, Claim.Status status, long refund, long deduction, List<ClaimItem> items) {
        return returnClaim(id, status, status.isFailed() ? "PAYMENT_019" : null, refund, deduction, true, PAYMENT_ID, items);
    }

    private static Claim unsettledReturn(long refund, long deduction, boolean restock, List<ClaimItem> items) {
        return returnClaim(2, Claim.Status.RESTORATION_FAILED, Claim.ORDER_STATUS_UNEXPECTED, refund, deduction, restock, PAYMENT_ID, items);
    }

    private static ClaimOrderSettlementPolicy.RefundCheck check(long paid, long settledRefund, long deduction, Long expected, boolean matched) {
        return new ClaimOrderSettlementPolicy.RefundCheck(krw(paid), krw(settledRefund), krw(deduction), expected == null ? null : krw(expected), matched);
    }

    private static OrderPayment paid(Money amount, long paymentId) {
        return new OrderPayment(5, ORDER_ID, paymentId, 7, amount, NOW, OrderPayment.Result.PAID, 99L, UUID.randomUUID(), null, null, NOW);
    }

    private static final OrderPayment PAID = paid(krw(8_000), PAYMENT_ID);

    private static Plan plan(Claim claim, Order order, List<Claim> others, OrderPayment payment) {
        return ClaimOrderSettlementPolicy.plan(claim, order, others, payment);
    }

    @ParameterizedTest
    @EnumSource(OrderStatus.class)
    @DisplayName("전 수량 취소 — 출고 전은 취소 완료(이미 취소 완료면 유지), 출고 뒤는 복원 없이 종결, 결제 대기 · 만료는 판정 불가")
    void wholeQuantityTable(OrderStatus status) {
        Map<OrderStatus, Object> expected = new EnumMap<>(OrderStatus.class);
        expected.put(OrderStatus.PENDING_PAYMENT, Blocker.ORDER_NOT_SETTLEABLE);
        expected.put(OrderStatus.EXPIRED, Blocker.ORDER_NOT_SETTLEABLE);
        expected.put(OrderStatus.PAID, Action.CANCEL_ORDER);
        expected.put(OrderStatus.MAKING, Action.CANCEL_ORDER);
        expected.put(OrderStatus.PREPARING, Action.CANCEL_ORDER);
        expected.put(OrderStatus.CANCEL_REQUESTED, Action.CANCEL_ORDER);
        expected.put(OrderStatus.CANCELED, Action.KEEP_ORDER);
        SHIPPED.forEach(shipped -> expected.put(shipped, Action.CLOSE_WITHOUT_RESTOCK));
        assertThat(expected).as("표가 모든 주문 상태를 덮는다").hasSize(OrderStatus.values().length);

        Plan plan = plan(unsettled(8_000, WHOLE), order(status), List.of(), PAID);

        assertResult(plan, expected.get(status), status);
        if (plan.action() == Action.CANCEL_ORDER || plan.action() == Action.KEEP_ORDER) {
            assertThat(plan.nextOrderStatus()).isEqualTo(OrderStatus.CANCELED);
            assertThat(plan.outcome()).isEqualTo(CancellationRefundPolicy.CancellationOutcome.CANCELED);
            assertThat(plan.notices()).isEmpty();
        }
    }

    @ParameterizedTest
    @EnumSource(OrderStatus.class)
    @DisplayName("일부 수량 취소 — 취소 요청은 결제 완료로, 결제 완료 · 제작 중은 유지, 상품 준비중 · 취소 완료는 판정 불가, 출고 뒤는 복원 없이 종결")
    void partialQuantityTable(OrderStatus status) {
        Map<OrderStatus, Object> expected = new EnumMap<>(OrderStatus.class);
        expected.put(OrderStatus.PENDING_PAYMENT, Blocker.ORDER_NOT_SETTLEABLE);
        expected.put(OrderStatus.EXPIRED, Blocker.ORDER_NOT_SETTLEABLE);
        expected.put(OrderStatus.PAID, Action.KEEP_ORDER);
        expected.put(OrderStatus.MAKING, Action.KEEP_ORDER);
        expected.put(OrderStatus.PREPARING, Blocker.ORDER_NOT_SETTLEABLE);
        expected.put(OrderStatus.CANCEL_REQUESTED, Action.RESUME_ORDER);
        expected.put(OrderStatus.CANCELED, Blocker.ORDER_NOT_SETTLEABLE);
        SHIPPED.forEach(shipped -> expected.put(shipped, Action.CLOSE_WITHOUT_RESTOCK));
        assertThat(expected).as("표가 모든 주문 상태를 덮는다").hasSize(OrderStatus.values().length);

        Plan plan = plan(unsettled(1_000, PARTIAL), order(status), List.of(), PAID);

        assertResult(plan, expected.get(status), status);
        if (plan.action() == Action.RESUME_ORDER || plan.action() == Action.KEEP_ORDER) {
            assertThat(plan.nextOrderStatus()).isEqualTo(plan.action() == Action.RESUME_ORDER ? OrderStatus.PAID : status);
            assertThat(plan.outcome()).isEqualTo(CancellationRefundPolicy.CancellationOutcome.PARTIALLY_CANCELED);
            assertThat(plan.notices()).containsExactly(Notice.REMAINING_QUANTITY_SHIPS);
        }
    }

    private static void assertResult(Plan plan, Object expected, OrderStatus status) {
        if (expected instanceof Blocker blocker) {
            assertThat(plan.blocker()).as(status.name()).isEqualTo(blocker);
            assertThat(plan.action()).isNull();
            assertThat(plan.nextOrderStatus()).isNull();
            assertThat(plan.restoresStock()).isFalse();
            assertThat(plan.settleable()).isFalse();
            return;
        }
        assertThat(plan.action()).as(status.name()).isEqualTo(expected);
        assertThat(plan.blocker()).isNull();
        assertThat(plan.settleable()).isTrue();
        assertThat(plan.refundCheck().matched()).isTrue();
        assertThat(plan.restoresStock()).isEqualTo(expected != Action.CLOSE_WITHOUT_RESTOCK);
        if (expected == Action.CLOSE_WITHOUT_RESTOCK) {
            assertThat(plan.nextOrderStatus()).isEqualTo(status);
            assertThat(plan.outcome()).isNull();
            assertThat(plan.notices()).containsExactly(Notice.RETRIEVE_SHIPPED_GOODS);
        }
    }

    @Test
    @DisplayName("앞선 부분 취소가 정산된 뒤 남은 수량 전부가 정리 불가면 전 수량 취소다 — 정산된 취소 환불 합(1,000 + 7,000)이 결제 총액과 맞는다")
    void settledPartialPlusUnsettledRemainderIsWholeQuantity() {
        Claim earlier = cancellation(3, Claim.Status.COMPLETED, null, 1_000, PARTIAL);

        Plan plan = plan(unsettled(7_000, REMAINDER), order(OrderStatus.PAID), List.of(earlier), PAID);

        assertThat(plan.action()).isEqualTo(Action.CANCEL_ORDER);
        assertThat(plan.refundCheck()).isEqualTo(new ClaimOrderSettlementPolicy.RefundCheck(krw(8_000), krw(8_000), null, krw(8_000), true));
    }

    @Test
    @DisplayName("거절된 취소는 수량 · 환불 합에 들지 않는다")
    void rejectedCancellationIsIgnored() {
        Claim rejected = cancellation(3, Claim.Status.REJECTED, null, 7_000, REMAINDER);

        Plan plan = plan(unsettled(1_000, PARTIAL), order(OrderStatus.CANCEL_REQUESTED), List.of(rejected), PAID);

        assertThat(plan.action()).isEqualTo(Action.RESUME_ORDER);
        assertThat(plan.refundCheck()).isEqualTo(new ClaimOrderSettlementPolicy.RefundCheck(krw(8_000), krw(1_000), null, krw(1_000), true));
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"PAID", "MAKING", "PREPARING", "CANCEL_REQUESTED", "CANCELED"})
    @DisplayName("출고 전 상태인데 출고 증거(출고 시각 · 배송 완료 시각만 남은 옛 출고 주문)가 있으면 전 수량 · 일부 수량 모두 판정 불가다 — 재고를 되돌리지 않는다")
    void preShipmentWithShipmentEvidenceIsNotSettleable(OrderStatus status) {
        for (Order evidence : List.of(order(status, NOW, null), order(status, null, NOW), order(status, NOW, NOW))) {
            String row = status + " shippedAt=" + evidence.shippedAt() + " deliveredAt=" + evidence.deliveredAt();
            assertThat(plan(unsettled(8_000, WHOLE), evidence, List.of(), PAID).blocker()).as("전 수량 " + row).isEqualTo(Blocker.ORDER_NOT_SETTLEABLE);
            assertThat(plan(unsettled(1_000, PARTIAL), evidence, List.of(), PAID).blocker()).as("일부 수량 " + row).isEqualTo(Blocker.ORDER_NOT_SETTLEABLE);
        }
    }

    @Test
    @DisplayName("같은 주문에 다른 정리 불가 취소가 남아 있으면 이 취소의 수량만 다룬다는 안내를 붙인다 — 정산이 끝난 취소 · 이 클레임 자신은 세지 않는다")
    void otherUnsettledCancellationNotice() {
        Claim other = cancellation(3, Claim.Status.RESTORATION_FAILED, Claim.ORDER_STATUS_UNEXPECTED, 7_000, REMAINDER);
        Claim settledOther = cancellation(3, Claim.Status.COMPLETED, null, 7_000, REMAINDER);

        Plan first = plan(unsettled(1_000, PARTIAL), order(OrderStatus.PAID), List.of(other), PAID);
        assertThat(first.action()).isEqualTo(Action.CANCEL_ORDER);
        assertThat(first.notices()).containsExactly(Notice.OTHER_UNSETTLED_CANCELLATION);
        assertThat(plan(unsettled(1_000, PARTIAL), order(OrderStatus.DELIVERED), List.of(other), PAID).notices())
            .containsExactly(Notice.RETRIEVE_SHIPPED_GOODS, Notice.OTHER_UNSETTLED_CANCELLATION);
        assertThat(plan(unsettled(1_000, PARTIAL), order(OrderStatus.PAID), List.of(settledOther), PAID).notices()).isEmpty();
        assertThat(plan(unsettled(1_000, PARTIAL), order(OrderStatus.PAID), List.of(unsettled(1_000, PARTIAL)), PAID).notices()).as("자기 자신")
            .containsExactly(Notice.REMAINING_QUANTITY_SHIPS);
        assertThat(Action.CANCEL_ORDER.getDescription()).contains("이 취소의 수량");
    }

    @Test
    @DisplayName("출고 시각이 없는 옛 출고 뒤 주문도 상태로 출고를 본다 — 복원 없이 종결")
    void shippedStatusWithoutShippedAtStillClosesWithoutRestock() {
        assertThat(plan(unsettled(8_000, WHOLE), order(OrderStatus.DELIVERED, null), List.of(), PAID).action()).isEqualTo(Action.CLOSE_WITHOUT_RESTOCK);
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"PENDING_PAYMENT", "EXPIRED"}, mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("같은 주문에 열린 취소(환불 대기 · 환불 실패)가 있으면 어느 상태든 다른 취소 진행 중이다")
    void otherOpenCancellationBlocks(OrderStatus status) {
        for (Claim.Status open : List.of(Claim.Status.REQUESTED, Claim.Status.REFUND_FAILED)) {
            Claim other = cancellation(3, open, open == Claim.Status.REFUND_FAILED ? "PAYMENT_019" : null, 7_000, REMAINDER);

            assertThat(plan(unsettled(1_000, PARTIAL), order(status), List.of(other), PAID).blocker()).as(status + "/" + open)
                .isEqualTo(Blocker.OTHER_CANCELLATION_OPEN);
        }
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"PENDING_PAYMENT", "EXPIRED"}, mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("취소 수량이 주문 수량을 넘거나 주문에 없는 항목이면 어느 상태든 판정 불가다")
    void quantityAnomalyIsNotSettleable(OrderStatus status) {
        Claim duplicate = cancellation(3, Claim.Status.COMPLETED, null, 1_000, PARTIAL);
        Claim unknownItem = unsettled(1_000, List.of(new ClaimItem(34, 99, 1, ClaimItem.Reason.OTHER)));

        assertThat(plan(unsettled(8_000, WHOLE), order(status), List.of(duplicate), PAID).blocker()).as("수량 초과").isEqualTo(Blocker.ORDER_NOT_SETTLEABLE);
        assertThat(plan(unknownItem, order(status), List.of(), PAID).blocker()).as("없는 항목").isEqualTo(Blocker.ORDER_NOT_SETTLEABLE);
    }

    @Test
    @DisplayName("정리 불가 취소 · 반품이 아니면 대상 아님이다 — 다른 복원 실패 · 환불 완료 · 열린 취소 · 승인 전 반품 · 다른 반품 복원 실패")
    void notTarget() {
        Claim restorationRejected = cancellation(2, Claim.Status.RESTORATION_FAILED, "PRODUCT_028", 8_000, WHOLE);
        Claim refunded = cancellation(2, Claim.Status.REFUNDED, null, 8_000, WHOLE);
        Claim requested = cancellation(2, Claim.Status.REQUESTED, null, 8_000, WHOLE);
        Claim requestedReturn = new Claim(2, ORDER_ID, UUID.randomUUID(), Claim.Type.RETURN, Claim.Status.REQUESTED, null, null, 0, null, null,
            List.of(new ClaimItem(35, 11, 1, ClaimItem.Reason.DEFECTIVE)), NOW, 4L);
        Claim returnRestorationRejected = returnClaim(2, Claim.Status.RESTORATION_FAILED, "PRODUCT_028", 7_000, 1_000, true, PAYMENT_ID, RETURN_WHOLE);
        Claim refundedReturn = returnClaim(2, Claim.Status.REFUNDED, 7_000, 1_000, RETURN_WHOLE);

        for (Claim claim : List.of(restorationRejected, refunded, requested, requestedReturn, returnRestorationRejected, refundedReturn)) {
            assertThat(plan(claim, order(OrderStatus.CANCEL_REQUESTED), List.of(), PAID).blocker()).as(claim.type() + "/" + claim.status())
                .isEqualTo(Blocker.NOT_TARGET);
            assertThat(plan(claim, order(OrderStatus.DELIVERED), List.of(), PAID).blocker()).as(claim.type() + "/" + claim.status())
                .isEqualTo(Blocker.NOT_TARGET);
        }
    }

    @ParameterizedTest
    @EnumSource(OrderStatus.class)
    @DisplayName("반품 전 수량 환불 (#695 PR-4) — 반품 요청 · 배송 완료는 반품 완료, 구매 확정은 그대로 + 안내, 반품 완료는 그대로, 그 밖은 판정 불가")
    void returnWholeQuantityTable(OrderStatus status) {
        Map<OrderStatus, Object> expected = new EnumMap<>(OrderStatus.class);
        EnumSet.allOf(OrderStatus.class).forEach(each -> expected.put(each, Blocker.ORDER_NOT_SETTLEABLE));
        expected.put(OrderStatus.RETURN_REQUESTED, Action.COMPLETE_RETURN);
        expected.put(OrderStatus.DELIVERED, Action.COMPLETE_RETURN);
        expected.put(OrderStatus.PURCHASE_CONFIRMED, Action.KEEP_ORDER);
        expected.put(OrderStatus.RETURNED, Action.KEEP_ORDER);

        Plan plan = plan(unsettledReturn(7_000, 1_000, true, RETURN_WHOLE), order(status), List.of(), PAID);

        assertThat(plan.refundCheck()).as("정산 합 7,000 + 차감 1,000 = 결제 총액").isEqualTo(check(8_000, 7_000, 1_000, 7_000L, true));
        assertReturnResult(plan, expected.get(status), status);
        if (plan.action() != null) {
            assertThat(plan.returnOutcome()).isEqualTo(ReturnRefundPolicy.ReturnOutcome.RETURNED);
            assertThat(plan.nextOrderStatus()).isEqualTo(status == OrderStatus.PURCHASE_CONFIRMED ? status : OrderStatus.RETURNED);
            assertThat(plan.notices()).as("재고로 되돌리는 반품은 수동 재고 조정 확인 안내가 먼저다")
                .isEqualTo(status == OrderStatus.PURCHASE_CONFIRMED ? List.of(Notice.MANUAL_RESTOCK_CHECK, Notice.PURCHASE_CONFIRMED_KEPT) : List.of(Notice.MANUAL_RESTOCK_CHECK));
        }
    }

    @ParameterizedTest
    @EnumSource(OrderStatus.class)
    @DisplayName("반품 일부 수량 환불 · 열린 반품 없음 (#695 PR-4) — 반품 요청은 배송 완료로, 배송 완료 · 구매 확정은 그대로, 반품 완료 · 그 밖은 판정 불가")
    void returnPartialQuantityTable(OrderStatus status) {
        Map<OrderStatus, Object> expected = new EnumMap<>(OrderStatus.class);
        EnumSet.allOf(OrderStatus.class).forEach(each -> expected.put(each, Blocker.ORDER_NOT_SETTLEABLE));
        expected.put(OrderStatus.RETURN_REQUESTED, Action.RESUME_DELIVERED);
        expected.put(OrderStatus.DELIVERED, Action.KEEP_ORDER);
        expected.put(OrderStatus.PURCHASE_CONFIRMED, Action.KEEP_ORDER);

        Plan plan = plan(unsettledReturn(1_000, 0, true, RETURN_PARTIAL), order(status), List.of(), PAID);

        assertThat(plan.refundCheck()).as("일부 반품은 맞아야 할 값을 하나로 정하지 않고 상한만 본다").isEqualTo(check(8_000, 1_000, 0, null, true));
        assertReturnResult(plan, expected.get(status), status);
        if (plan.action() != null) {
            assertThat(plan.returnOutcome()).isEqualTo(ReturnRefundPolicy.ReturnOutcome.DELIVERED);
            assertThat(plan.nextOrderStatus()).isEqualTo(status == OrderStatus.PURCHASE_CONFIRMED ? status : OrderStatus.DELIVERED);
            assertThat(plan.notices()).containsExactly(Notice.MANUAL_RESTOCK_CHECK);
        }
    }

    @ParameterizedTest
    @EnumSource(OrderStatus.class)
    @DisplayName("반품 일부 수량 환불 + 같은 주문의 열린 반품 (#695 PR-4) — 반품 요청은 그대로 + 안내, 배송 완료 · 구매 확정 · 그 밖은 판정 불가(배송 완료 + 열린 반품은 막는다)")
    void returnWithOpenReturnTable(OrderStatus status) {
        for (Claim.Status open : List.of(Claim.Status.REQUESTED, Claim.Status.APPROVED, Claim.Status.REFUND_FAILED)) {
            Claim other = returnClaim(3, open, 6_500, 500, RETURN_REMAINDER);

            Plan plan = plan(unsettledReturn(1_000, 0, true, RETURN_PARTIAL), order(status), List.of(other), PAID);

            String row = status + "/" + open;
            if (status == OrderStatus.RETURN_REQUESTED) {
                assertThat(plan.action()).as(row).isEqualTo(Action.KEEP_ORDER);
                assertThat(plan.returnOutcome()).isEqualTo(ReturnRefundPolicy.ReturnOutcome.STILL_REQUESTED);
                assertThat(plan.nextOrderStatus()).isEqualTo(OrderStatus.RETURN_REQUESTED);
                assertThat(plan.restoresStock()).isTrue();
                assertThat(plan.notices()).containsExactly(Notice.MANUAL_RESTOCK_CHECK, Notice.OTHER_RETURN_OPEN);
            } else {
                assertThat(plan.blocker()).as(row).isEqualTo(Blocker.ORDER_NOT_SETTLEABLE);
            }
        }
    }

    /** 반품 판정 결과 — 반품은 출고 증거 · 출고 보류와 무관하고 재고 복원은 승인 기록을 따른다(이 표는 재고로 되돌림). */
    private static void assertReturnResult(Plan plan, Object expected, OrderStatus status) {
        if (expected instanceof Blocker blocker) {
            assertThat(plan.blocker()).as(status.name()).isEqualTo(blocker);
            assertThat(plan.action()).isNull();
            assertThat(plan.returnOutcome()).isNull();
            assertThat(plan.restoresStock()).isFalse();
            return;
        }
        assertThat(plan.action()).as(status.name()).isEqualTo(expected);
        assertThat(plan.settleable()).isTrue();
        assertThat(plan.outcome()).as("취소 판정은 없다").isNull();
        assertThat(plan.restoresStock()).isTrue();
    }

    @Test
    @DisplayName("반품 재고는 승인 기록을 따른다 (#695 PR-4) — 재고로 되돌리지 않기로 한 반품은 복원 없이 정리하고 안내를 붙인다. 정리 방법은 같다")
    void returnRestockFollowsApproval() {
        Plan whole = plan(unsettledReturn(7_000, 1_000, false, RETURN_WHOLE), order(OrderStatus.DELIVERED), List.of(), PAID);
        Plan partial = plan(unsettledReturn(1_000, 0, false, RETURN_PARTIAL), order(OrderStatus.RETURN_REQUESTED), List.of(), PAID);
        Plan confirmed = plan(unsettledReturn(7_000, 1_000, false, RETURN_WHOLE), order(OrderStatus.PURCHASE_CONFIRMED), List.of(), PAID);

        assertThat(whole.action()).isEqualTo(Action.COMPLETE_RETURN);
        assertThat(whole.restoresStock()).isFalse();
        assertThat(whole.notices()).containsExactly(Notice.RETURN_NOT_RESTOCKED);
        assertThat(partial.action()).isEqualTo(Action.RESUME_DELIVERED);
        assertThat(partial.restoresStock()).isFalse();
        assertThat(partial.notices()).containsExactly(Notice.RETURN_NOT_RESTOCKED);
        assertThat(confirmed.notices()).containsExactly(Notice.RETURN_NOT_RESTOCKED, Notice.PURCHASE_CONFIRMED_KEPT);
        assertThat(plan(unsettledReturn(7_000, 1_000, true, RETURN_WHOLE), order(OrderStatus.DELIVERED, null), List.of(), PAID).restoresStock())
            .as("출고 시각이 없어도 · 있어도 승인 기록이 정본이다").isTrue();
    }

    @Test
    @DisplayName("같은 주문에 다른 정리 불가 반품이 남아 있으면 안내를 붙인다 — 두 반품이 함께 전 수량이면 각각 반품 완료 · 그대로로 정리한다")
    void otherUnsettledReturnNotice() {
        Claim otherUnsettled = returnClaim(3, Claim.Status.RESTORATION_FAILED, Claim.ORDER_STATUS_UNEXPECTED, 6_500, 500, true, PAYMENT_ID, RETURN_REMAINDER);
        Claim target = unsettledReturn(1_000, 0, true, RETURN_PARTIAL);

        Plan first = plan(target, order(OrderStatus.DELIVERED), List.of(otherUnsettled), PAID);
        Plan afterFirst = plan(otherUnsettled, order(OrderStatus.RETURNED), List.of(returnClaim(2, Claim.Status.COMPLETED, 1_000, 0, RETURN_PARTIAL)), PAID);

        assertThat(first.action()).isEqualTo(Action.COMPLETE_RETURN);
        assertThat(first.notices()).containsExactly(Notice.MANUAL_RESTOCK_CHECK, Notice.OTHER_UNSETTLED_RETURN);
        assertThat(first.refundCheck()).isEqualTo(check(8_000, 7_500, 500, 7_500L, true));
        assertThat(afterFirst.action()).isEqualTo(Action.KEEP_ORDER);
        assertThat(afterFirst.notices()).containsExactly(Notice.MANUAL_RESTOCK_CHECK);
    }

    @Test
    @DisplayName("정리할 클레임 더 있음 안내는 대상 유형과 무관하다 — 반품을 정리할 때 정리 불가 취소, 취소를 정리할 때 정리 불가 반품이 남아 있으면 그 유형의 안내를 붙인다")
    void otherUnsettledNoticeAcrossTypes() {
        // A 취소(1,000)와 B 반품(환불 6,500 + 차감 500)이 함께 정리 불가 — 합 8,000 = 결제 총액
        Claim cancellationA = unsettled(1_000, PARTIAL);
        Claim returnB = returnClaim(3, Claim.Status.RESTORATION_FAILED, Claim.ORDER_STATUS_UNEXPECTED, 6_500, 500, false, PAYMENT_ID, RETURN_REMAINDER);

        Plan settleReturn = plan(returnB, order(OrderStatus.DELIVERED), List.of(cancellationA), PAID);
        Plan settleCancellation = plan(cancellationA, order(OrderStatus.DELIVERED), List.of(returnB), PAID);

        assertThat(settleReturn.action()).isEqualTo(Action.COMPLETE_RETURN);
        assertThat(settleReturn.notices()).containsExactly(Notice.RETURN_NOT_RESTOCKED, Notice.OTHER_UNSETTLED_CANCELLATION);
        assertThat(settleCancellation.action()).isEqualTo(Action.CLOSE_WITHOUT_RESTOCK);
        assertThat(settleCancellation.notices()).containsExactly(Notice.RETRIEVE_SHIPPED_GOODS, Notice.OTHER_UNSETTLED_RETURN);
        assertThat(plan(cancellationA, order(OrderStatus.DELIVERED), List.of(returnClaim(3, Claim.Status.COMPLETED, 6_500, 500, RETURN_REMAINDER)), PAID)
            .notices()).as("정산이 끝난 반품은 세지 않는다 — 기존 결과와 같다").containsExactly(Notice.RETRIEVE_SHIPPED_GOODS);
        assertThat(plan(returnB, order(OrderStatus.DELIVERED), List.of(cancellation(4, Claim.Status.COMPLETED, null, 1_000, PARTIAL)), PAID).notices())
            .as("정산이 끝난 취소는 세지 않는다 — 기존 결과와 같다").containsExactly(Notice.RETURN_NOT_RESTOCKED);
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"DELIVERED", "RETURNED"})
    @DisplayName("취소 정리도 같은 주문에 정산된 반품이 있으면 Sc + Sr + D 를 대조한다 (#695 PR-4, 의도한 강화) — 맞으면 통과, 넘치면 환불 합계 불일치다")
    void cancellationWithSettledReturnChecksWholeSum(OrderStatus status) {
        // 남은 수량 B 전부 반품 — 취소 1,000 + 반품 6,500 + 차감 500 = 8,000
        Claim settledReturn = returnClaim(3, Claim.Status.COMPLETED, 6_500, 500, RETURN_REMAINDER);
        Plan matched = plan(unsettled(1_000, PARTIAL), order(status), List.of(settledReturn), PAID);

        assertThat(matched.action()).isEqualTo(Action.CLOSE_WITHOUT_RESTOCK);
        assertThat(matched.refundCheck()).isEqualTo(check(8_000, 7_500, 500, 7_500L, true));

        // 취소 환불만 보면(PR-3) 맞지만 반품 환불이 500 넘친다 — 합 8,500 > 결제 총액
        Claim overReturn = returnClaim(3, Claim.Status.COMPLETED, 7_000, 500, RETURN_REMAINDER);
        Plan mismatched = plan(unsettled(1_000, PARTIAL), order(status), List.of(overReturn), PAID);

        assertThat(mismatched.blocker()).isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);
        assertThat(mismatched.refundCheck()).isEqualTo(check(8_000, 8_000, 500, 7_500L, false));
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"DELIVERED", "RETURN_REQUESTED", "PURCHASE_CONFIRMED", "RETURNED"})
    @DisplayName("반품도 열린 취소 · 수량 이상(정산 수량 초과 · 없는 항목 · 취소된 수량의 반품)이면 막는다 (#695 PR-4)")
    void returnBlockedByOpenCancellationOrQuantityAnomaly(OrderStatus status) {
        Claim target = unsettledReturn(7_000, 1_000, true, RETURN_WHOLE);
        Claim openCancellation = cancellation(3, Claim.Status.REQUESTED, null, 1_000, PARTIAL);
        Claim duplicate = returnClaim(3, Claim.Status.COMPLETED, 1_000, 0, RETURN_PARTIAL);
        Claim unknownItem = unsettledReturn(1_000, 0, true, List.of(new ClaimItem(44, 99, 1, ClaimItem.Reason.DEFECTIVE)));
        Claim everythingCanceled = cancellation(3, Claim.Status.COMPLETED, null, 8_000, WHOLE);

        assertThat(plan(target, order(status), List.of(openCancellation), PAID).blocker()).as("열린 취소").isEqualTo(Blocker.OTHER_CANCELLATION_OPEN);
        assertThat(plan(target, order(status), List.of(duplicate), PAID).blocker()).as("수량 초과").isEqualTo(Blocker.ORDER_NOT_SETTLEABLE);
        assertThat(plan(unknownItem, order(status), List.of(), PAID).blocker()).as("없는 항목").isEqualTo(Blocker.ORDER_NOT_SETTLEABLE);
        assertThat(plan(unsettledReturn(1_000, 0, true, RETURN_PARTIAL), order(status), List.of(everythingCanceled), PAID).blocker()).as("취소된 수량의 반품")
            .isEqualTo(Blocker.ORDER_NOT_SETTLEABLE);
    }

    @Test
    @DisplayName("반품 돈 대조 (#695 PR-4) — 전량이면 취소 환불 + 반품 환불 + 차감 = 결제 총액, 일부면 상한만. 넘침 · 모자람 · 다른 결제 아이디는 환불 합계 불일치다")
    void returnRefundCheck() {
        Order delivered = order(OrderStatus.DELIVERED);
        Claim canceledA = cancellation(3, Claim.Status.COMPLETED, null, 1_000, PARTIAL);

        Plan mixed = plan(unsettledReturn(6_000, 1_000, true, RETURN_REMAINDER), delivered, List.of(canceledA), PAID);
        assertThat(mixed.action()).as("부분 취소 뒤 남은 수량 전부 반품").isEqualTo(Action.COMPLETE_RETURN);
        assertThat(mixed.refundCheck()).isEqualTo(check(8_000, 7_000, 1_000, 7_000L, true));

        assertThat(plan(unsettledReturn(6_000, 1_000, true, RETURN_REMAINDER), delivered, List.of(cancellation(3, Claim.Status.COMPLETED, null, 1_500, PARTIAL)),
            PAID).blocker()).as("취소 환불이 산식과 다름").isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);
        Plan over = plan(unsettledReturn(7_500, 1_000, true, RETURN_WHOLE), delivered, List.of(), PAID);
        assertThat(over.blocker()).as("전량 넘침").isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);
        assertThat(over.refundCheck()).isEqualTo(check(8_000, 7_500, 1_000, 7_000L, false));
        assertThat(plan(unsettledReturn(6_000, 1_000, true, RETURN_WHOLE), delivered, List.of(), PAID).blocker()).as("전량 모자람")
            .isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);
        Plan partialOver = plan(unsettledReturn(8_500, 0, true, RETURN_PARTIAL), delivered, List.of(), PAID);
        assertThat(partialOver.blocker()).as("일부인데 결제 총액 넘침").isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);
        assertThat(partialOver.refundCheck()).isEqualTo(check(8_000, 8_500, 0, null, false));
        assertThat(plan(unsettledReturn(1_000, 7_001, true, RETURN_PARTIAL), delivered, List.of(), PAID).blocker()).as("일부인데 차감 포함 넘침")
            .isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);

        Claim otherPaymentReturn = returnClaim(3, Claim.Status.COMPLETED, null, 6_500, 500, true, 78, RETURN_REMAINDER);
        assertThat(plan(unsettledReturn(1_000, 0, true, RETURN_PARTIAL), delivered, List.of(otherPaymentReturn), PAID).blocker()).as("정산된 반품의 결제")
            .isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);
        assertThat(plan(returnClaim(2, Claim.Status.RESTORATION_FAILED, Claim.ORDER_STATUS_UNEXPECTED, 7_000, 1_000, true, 78, RETURN_WHOLE), delivered,
            List.of(), PAID).blocker()).as("정리할 반품의 결제").isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);
        Plan noPayment = plan(unsettledReturn(7_000, 1_000, true, RETURN_WHOLE), delivered, List.of(), null);
        assertThat(noPayment.blocker()).as("결제 기록 없음").isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);
        assertThat(noPayment.refundCheck()).isEqualTo(new ClaimOrderSettlementPolicy.RefundCheck(null, krw(7_000), krw(1_000), krw(7_000), false));
        assertThat(plan(unsettledReturn(7_000, 1_000, true, RETURN_WHOLE), delivered, List.of(), paid(krw(9_000), PAYMENT_ID)).blocker()).as("결제 총액 다름")
            .isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);
    }

    @Test
    @DisplayName("반품이 없는 주문의 돈 대조는 반품 정리 전과 같다 — 차감액 칸은 null 이다")
    void refundCheckWithoutReturnKeepsShape() {
        assertThat(plan(unsettled(8_000, WHOLE), order(OrderStatus.CANCEL_REQUESTED), List.of(), PAID).refundCheck().returnDeduction()).isNull();
        Claim rejectedReturn = returnClaim(3, Claim.Status.REJECTED, 0, 0, RETURN_PARTIAL);
        Claim requestedReturn = returnClaim(4, Claim.Status.REQUESTED, 0, 0, RETURN_PARTIAL);
        assertThat(plan(unsettled(8_000, WHOLE), order(OrderStatus.DELIVERED), List.of(rejectedReturn, requestedReturn), PAID).refundCheck())
            .as("거절 · 승인 전 반품은 돈 대조에 들지 않는다").isEqualTo(new ClaimOrderSettlementPolicy.RefundCheck(krw(8_000), krw(8_000), null, krw(8_000), true));
    }

    /** 무료배송 경계 — 상품 합계가 기준 이상이라 무료배송이고, 첫 취소가 기준 아래로 내려 배송비를 다시 받는다. 금액은 모두 가짜다. */
    private record FreeShippingCase(String name, OrderQuote quote, String country) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static Stream<FreeShippingCase> freeShippingCases() {
        OrderQuote krwQuote = domesticQuote(quoteLine(101, 30_000, 1), quoteLine(102, 10_000, 2));
        ShippingFeeQuote usdFee = new ShippingFeeQuote(usd(0), usd(500), true, usd(0), null, usd(10_000), 4L, ShippingScope.INTERNATIONAL, "북미", usd(2_000),
            1_500);
        OrderQuote usdQuote = new OrderQuote(CurrencyCode.USD, List.of(usdLine(101, 4_550, 1), usdLine(102, 3_000, 2)), usd(10_550), usdFee, usd(10_550), "US");
        return Stream.of(new FreeShippingCase("KRW 국내 — 50,000 기준에 딱 맞음", krwQuote, "KR"),
            new FreeShippingCase("USD 해외 — 100.00 기준, 재부과는 기본료 + 무게 요금", usdQuote, "US"));
    }

    private static Money usd(long cents) {
        return Money.of(cents, CurrencyCode.USD);
    }

    private static OrderQuoteLine usdLine(long skuId, long cents, int quantity) {
        return OrderQuoteLine.of(skuId, skuId + 7000, "상품" + skuId, "옵션" + skuId, usd(cents), quantity, OrderCustomOptions.empty(), false, 500, "6211420000");
    }

    private static List<ClaimItem> items(long orderItemId, int quantity) {
        return List.of(new ClaimItem(30 + orderItemId, orderItemId, quantity, ClaimItem.Reason.OTHER));
    }

    @ParameterizedTest
    @MethodSource("freeShippingCases")
    @DisplayName("돈 대조 — 정상 접수 산식(breakdown · remaining)으로 만든 단계별 환불은 무료배송 기준 아래로 내려가 배송비를 다시 받아도 맞고, 재부과를 빠뜨리면 어긋난다")
    void multiStepRefundsFromPolicyFormulaMatch(FreeShippingCase scenario) {
        Order order = order(scenario.quote(), scenario.country(), OrderStatus.PAID, null, null);
        Money total = scenario.quote().totalAmount();
        OrderPayment payment = paid(total, PAYMENT_ID);
        long first = order.itemIds().get(0);
        long second = order.itemIds().get(1);

        // 1단계(정산 끝): 둘째 줄 1개 — 기준 아래로 내려가 배송비를 다시 받는다(환불 = 상품 금액 − 재부과)
        CancellationRefundPolicy.RefundBreakdown crossing = CancellationRefundPolicy.breakdown(order, Map.of(), Map.of(second, 1));
        assertThat(crossing.shippingFeeRecharge()).as("배송비 재부과").isPositive();
        Money step1Refund = crossing.toRefund().toMoney();
        Claim step1 = cancellation(3, Claim.Status.COMPLETED, null, step1Refund, PAYMENT_ID, items(second, 1));

        // 2단계(정리 불가): 첫 줄 전부 — 남은 둘째 줄 1개는 출고, 정산 합 = 결제 총액 − 남은 수량 금액
        Money step2Refund = CancellationRefundPolicy.breakdown(order, Map.of(second, 1), Map.of(first, 1)).toRefund().toMoney();
        Claim step2 = cancellation(2, Claim.Status.RESTORATION_FAILED, Claim.ORDER_STATUS_UNEXPECTED, step2Refund, PAYMENT_ID, items(first, 1));
        Money settled = step1Refund.plus(step2Refund);
        Plan keep = plan(step2, order, List.of(step1), payment);
        assertThat(keep.action()).isEqualTo(Action.KEEP_ORDER);
        assertThat(keep.refundCheck()).isEqualTo(new ClaimOrderSettlementPolicy.RefundCheck(total, settled, null, settled, true));

        // 재부과를 빠뜨린 1단계 환불(상품 금액 그대로)이면 정산 합이 남은 수량 기준보다 크다
        Claim withoutRecharge = cancellation(3, Claim.Status.COMPLETED, null, Money.of(crossing.itemsAmount(), total.currency()), PAYMENT_ID,
            items(second, 1));
        assertThat(plan(step2, order, List.of(withoutRecharge), payment).blocker()).isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);

        // 3단계(정리 불가): 남은 수량 전부 — 전체 취소 접수와 같은 remaining 산식이고, 정산 합이 결제 총액이 된다
        Claim step2Done = cancellation(2, Claim.Status.COMPLETED, null, step2Refund, PAYMENT_ID, items(first, 1));
        CancellationRefundPolicy.RemainingCancellation rest = CancellationRefundPolicy.remaining(order, List.of(step1, step2Done));
        assertThat(rest.settledRefund()).isEqualTo(settled);
        List<ClaimItem> restItems = rest.quantities().entrySet().stream()
            .map(entry -> new ClaimItem(50 + entry.getKey(), entry.getKey(), entry.getValue(), ClaimItem.Reason.OTHER)).toList();
        Claim step3 = cancellation(4, Claim.Status.RESTORATION_FAILED, Claim.ORDER_STATUS_UNEXPECTED, rest.refund(), PAYMENT_ID, restItems);
        Plan cancel = plan(step3, order, List.of(step1, step2Done), payment);
        assertThat(cancel.action()).isEqualTo(Action.CANCEL_ORDER);
        assertThat(cancel.refundCheck()).isEqualTo(new ClaimOrderSettlementPolicy.RefundCheck(total, total, null, total, true));
    }

    @Test
    @DisplayName("돈 대조 ① 결제 완료 기록 없음 · 결제 아이디 다름(정리할 클레임 · 정산된 다른 취소)은 환불 합계 불일치다")
    void paymentRecordMismatch() {
        Claim target = unsettled(8_000, WHOLE);
        Claim otherPayment = cancellation(3, Claim.Status.COMPLETED, null, krw(1_000), 78, PARTIAL);

        assertThat(plan(target, order(OrderStatus.CANCEL_REQUESTED), List.of(), null).blocker()).as("기록 없음").isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);
        assertThat(plan(target, order(OrderStatus.CANCEL_REQUESTED), List.of(), paid(krw(8_000), 78)).blocker()).as("다른 결제")
            .isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);
        assertThat(plan(unsettled(7_000, REMAINDER), order(OrderStatus.CANCEL_REQUESTED), List.of(otherPayment), PAID).blocker()).as("정산된 취소의 결제")
            .isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);
        assertThat(plan(target, order(OrderStatus.CANCEL_REQUESTED), List.of(), null).refundCheck())
            .isEqualTo(new ClaimOrderSettlementPolicy.RefundCheck(null, krw(8_000), null, krw(8_000), false));
    }

    @Test
    @DisplayName("돈 대조 ② 결제 · 환불 통화가 주문과 다르면 환불 합계 불일치다")
    void currencyMismatch() {
        Money usd = Money.of(8_000, CurrencyCode.USD);

        assertThat(plan(unsettled(8_000, WHOLE), order(OrderStatus.CANCEL_REQUESTED), List.of(), paid(usd, PAYMENT_ID)).blocker()).as("결제 통화")
            .isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);
        Plan refundInUsd = plan(cancellation(2, Claim.Status.RESTORATION_FAILED, Claim.ORDER_STATUS_UNEXPECTED, usd, PAYMENT_ID, WHOLE),
            order(OrderStatus.CANCEL_REQUESTED), List.of(), PAID);
        assertThat(refundInUsd.blocker()).as("환불 통화").isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);
        assertThat(refundInUsd.refundCheck().settledRefund()).isNull();
    }

    @Test
    @DisplayName("돈 대조 ③ 결제 총액이 주문서 총액과 다르면 환불 합계 불일치다")
    void paidTotalMismatch() {
        Plan plan = plan(unsettled(8_000, WHOLE), order(OrderStatus.CANCEL_REQUESTED), List.of(), paid(krw(9_000), PAYMENT_ID));

        assertThat(plan.blocker()).isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);
        assertThat(plan.refundCheck()).isEqualTo(new ClaimOrderSettlementPolicy.RefundCheck(krw(9_000), krw(8_000), null, krw(8_000), false));
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"CANCEL_REQUESTED", "PAID", "DELIVERED"})
    @DisplayName("돈 대조 ④ 정산된 취소 환불 합이 결제 총액 − 남은 수량 금액과 다르면 환불 합계 불일치다 — 출고 뒤 종결에도 적용한다")
    void settledRefundTotalMismatch(OrderStatus status) {
        Plan plan = plan(unsettled(1_500, PARTIAL), order(status), List.of(), PAID);

        assertThat(plan.blocker()).isEqualTo(Blocker.REFUND_TOTAL_MISMATCH);
        assertThat(plan.refundCheck()).isEqualTo(new ClaimOrderSettlementPolicy.RefundCheck(krw(8_000), krw(1_500), null, krw(1_000), false));
    }

    @Test
    @DisplayName("판정 입력은 목록의 같은 클레임을 넘겨받은 값으로 바꾼 것이다 — 다른 주문의 클레임은 부르는 쪽 오류다")
    void claimReplacesStoredCopyAndRejectsOtherOrder() {
        Claim stale = cancellation(2, Claim.Status.REQUESTED, null, 8_000, WHOLE);
        Claim foreign = new Claim(3, 2, UUID.randomUUID(), Claim.Type.CANCELLATION, Claim.Status.COMPLETED, krw(1_000), PAYMENT_ID, 0, null, null, PARTIAL, NOW, 4L);

        assertThat(plan(unsettled(8_000, WHOLE), order(OrderStatus.CANCEL_REQUESTED), List.of(stale), PAID).action()).isEqualTo(Action.CANCEL_ORDER);
        assertThatThrownBy(() -> plan(unsettled(8_000, WHOLE), order(OrderStatus.CANCEL_REQUESTED), List.of(foreign), PAID))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("막힌 판정에는 정리 결과가 없고, 정리 방법은 맞는 돈 대조 · 유형에 맞는 판정 · 재고 복원 짝과만 있다")
    void planInvariants() {
        ClaimOrderSettlementPolicy.RefundCheck matched = new ClaimOrderSettlementPolicy.RefundCheck(krw(1), krw(1), null, krw(1), true);
        ClaimOrderSettlementPolicy.RefundCheck mismatched = ClaimOrderSettlementPolicy.RefundCheck.notChecked();
        CancellationRefundPolicy.CancellationOutcome canceled = CancellationRefundPolicy.CancellationOutcome.CANCELED;
        ReturnRefundPolicy.ReturnOutcome returned = ReturnRefundPolicy.ReturnOutcome.RETURNED;

        assertThat(mismatched).as("대조하지 못함은 모든 칸이 비고 어긋남이다").isEqualTo(new ClaimOrderSettlementPolicy.RefundCheck(null, null, null, null, false));
        assertThatThrownBy(() -> new Plan(null, null, null, null, null, false, matched, List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Plan(Action.KEEP_ORDER, Blocker.NOT_TARGET, null, null, OrderStatus.PAID, false, matched, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Plan(null, Blocker.NOT_TARGET, null, null, OrderStatus.PAID, false, matched, List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Plan(null, Blocker.NOT_TARGET, null, returned, null, false, matched, List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Plan(null, Blocker.NOT_TARGET, null, null, null, true, matched, List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Plan(Action.KEEP_ORDER, null, canceled, null, OrderStatus.CANCELED, true, mismatched, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Plan(Action.CLOSE_WITHOUT_RESTOCK, null, canceled, null, OrderStatus.SHIPPING, false, matched, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Plan(Action.CLOSE_WITHOUT_RESTOCK, null, null, null, OrderStatus.SHIPPING, true, matched, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Plan(Action.CANCEL_ORDER, null, canceled, null, OrderStatus.CANCELED, false, matched, List.of()))
            .as("취소는 재고 복원으로 잇는다").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Plan(Action.COMPLETE_RETURN, null, canceled, null, OrderStatus.RETURNED, true, matched, List.of()))
            .as("반품 방법에 취소 판정").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Plan(Action.KEEP_ORDER, null, canceled, returned, OrderStatus.RETURNED, true, matched, List.of()))
            .as("판정 둘").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Plan(Action.KEEP_ORDER, null, null, null, OrderStatus.RETURNED, true, matched, List.of()))
            .as("판정 없음").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Plan(Action.KEEP_ORDER, null, canceled, null, OrderStatus.CANCELED, false, matched, List.of()))
            .as("취소 그대로는 재고 복원").isInstanceOf(IllegalArgumentException.class);
        assertThat(new Plan(Action.KEEP_ORDER, null, null, returned, OrderStatus.RETURNED, false, matched, List.of()).settleable()).isTrue();
        assertThat(new Plan(Action.COMPLETE_RETURN, null, null, returned, OrderStatus.RETURNED, true, matched, List.of()).restoresStock()).isTrue();
    }
}
