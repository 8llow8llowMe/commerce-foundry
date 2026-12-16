package com.commercefoundry.domainlayer.order.support;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.krw;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.order.application.command.OrderOverdueFulfillmentQuery;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.ClaimOrderSettlementPreviewInfo;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderOverdueFulfillmentQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderPaymentRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimOrderSettlementProcessor;
import com.commercefoundry.domainlayer.order.domain.model.CancellationRefundPolicy;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Action;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Notice;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderCancelReason;
import com.commercefoundry.domainlayer.order.domain.model.OrderPayment;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusHistory;
import com.commercefoundry.global.properties.ClaimOrderSettlementProperties;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * H2 · PostgreSQL 에서 같게 확인하는 정리 불가 취소의 주문 정리 저장 계약 (#695 PR-2) — 실제 Processor · 트랜잭션 · DB 다. 결제 취소 · 재고 복원은 부르지 않는다
 * (Processor 가 주입받지 않는다). 정리 뒤 출고 보류가 세 사본({@link Claim#holdsFulfillment()} · {@code ClaimRepositoryAdapter} 의 존재 질의 ·
 * {@code OrderOverdueFulfillmentQueryAdapter} 의 지연 후보 질의)에서 모두 풀리는지와, 새 결정 종류({@code ORDER_SETTLEMENT}) 행이 claim · claim_decision
 * check 제약을 통과하는지가 핵심이다.
 *
 * <p>주문 항목은 SKU 101 × 2(10,000) · SKU 102 × 1(5,000), 배송비 3,000 — 결제 총액 28,000. 클레임 환불액은 정상 접수와 같은 산식
 * ({@link CancellationRefundPolicy#breakdown})으로 만든다. 테스트 값은 모두 가짜다.
 */
public abstract class ClaimOrderSettlementContract {
    private static final AtomicLong IDS = new AtomicLong(996_000);
    private static final Instant APPROVED_BASE = Instant.parse("2001-01-01T00:00:00Z");
    protected static final long MEMBER = 7L;
    protected static final long ADMIN = 9L;
    protected static final String REASON = "결제사 화면에서 환불 완료 확인, 주문 상태를 환불 결과에 맞춘다";
    @Autowired protected OrderRepositoryPort orders;
    @Autowired protected ClaimRepositoryPort claims;
    @Autowired protected OrderPaymentRepositoryPort payments;
    @Autowired protected OrderOverdueFulfillmentQueryPort overdue;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected PlatformTransactionManager transactionManager;
    @Autowired protected ClaimOrderSettlementProcessor settlement;

    /** 주문 정리 기능을 켠다 — 기본값(꺼짐)은 Processor 단위 시험이 본다. */
    @TestConfiguration
    public static class SettlementEnabled {
        @Bean
        ClaimOrderSettlementProperties claimOrderSettlementProperties() {
            return new ClaimOrderSettlementProperties(true);
        }
    }

    /** 결제 완료 기록까지 저장한 주문 — 클레임 팩토리에 넘길 결제 완료 주문 값 · 결제 아이디 · 승인 시각(주문마다 다르다). */
    protected record PaidOrder(Order paid, long paymentId, Instant approvedAt) {
        public long id() {
            return paid.id();
        }

        public long itemId(int line) {
            return paid.itemIds().get(line);
        }
    }

    /** 정리 불가 취소 한 건과 그 주문의 승인 시각. */
    protected record Seeded(Claim claim, Instant approvedAt) {
    }

    protected TransactionTemplate tx() {
        return new TransactionTemplate(transactionManager);
    }

    /** 결제 완료(결제 완료 기록 포함) 주문에 전량 취소 환불이 기록됐는데 주문을 정리하지 못해 클레임이 정리 불가로 닫힌 상태. 주문은 {@code status} 로 둔다. */
    protected Seeded unsettledWholeCancellation(OrderStatus status) {
        PaidOrder order = paidOrder();
        Claim claim = unsettledClaim(order, Map.of(), Map.of(order.itemId(0), 2, order.itemId(1), 1));
        setOrderStatus(order.id(), status);
        return new Seeded(claim, order.approvedAt());
    }

    /** 같은 상태의 SKU 102 × 1 부분 취소(환불 5,000 — 남은 20,000 은 무료배송 기준 밖이라 배송비를 그대로 둔다). */
    protected Seeded unsettledPartialCancellation(OrderStatus status) {
        PaidOrder order = paidOrder();
        Claim claim = unsettledClaim(order, Map.of(), Map.of(order.itemId(1), 1));
        setOrderStatus(order.id(), status);
        return new Seeded(claim, order.approvedAt());
    }

    protected PaidOrder paidOrder() {
        long id = IDS.incrementAndGet();
        Instant approvedAt = APPROVED_BASE.plusSeconds(id);
        Order order = Order.place(id, MEMBER, domesticQuote(quoteLine(101, 10_000, 2), quoteLine(102, 5_000, 1)), IDS::incrementAndGet, address("KR"),
            IDS.incrementAndGet(), Instant.now().plusSeconds(600));
        long paymentId = IDS.incrementAndGet();
        Order paid = new Order(order.id(), order.memberId(), OrderStatus.PAID, order.quote(), order.itemIds(), order.shippingAddress(),
            order.stockReservationId(), order.paymentDueAt(), null, null, null, 1L);
        tx().executeWithoutResult(s -> {
            orders.insert(order, OrderStatusHistory.created(IDS.incrementAndGet(), order));
            payments.insert(OrderPayment.paid(IDS.incrementAndGet(), paid, paymentId, order.quote().totalAmount(), approvedAt, UUID.randomUUID()));
        });
        setOrderStatus(id, OrderStatus.PAID);
        return new PaidOrder(paid, paymentId, approvedAt);
    }

    /**
     * 이 주문에 정리 불가 취소 한 건을 더한다 — 환불액은 접수와 같은 산식({@code breakdown(이미 취소된 수량, 이번 수량)}), 환불 기록 뒤 주문을 정리하지 못해
     * {@code RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED)} 다.
     */
    protected Claim unsettledClaim(PaidOrder order, Map<Long, Integer> alreadyCanceled, Map<Long, Integer> toCancel) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Claim requested = Claim.requestCancellation(IDS.incrementAndGet(), order.paid(), UUID.randomUUID(), toCancel, order.paymentId(),
            CancellationRefundPolicy.breakdown(order.paid(), alreadyCanceled, toCancel).toRefund().toMoney(), OrderCancelReason.ORDER_MISTAKE,
            IDS::incrementAndGet, now, Duration.ofMinutes(2));
        return tx().execute(s -> {
            Claim stored = claims.insert(requested);
            return claims.update(claims.update(stored.markRefunded(now)).failRestoration(Claim.ORDER_STATUS_UNEXPECTED));
        });
    }

    protected void setOrderStatus(long orderId, OrderStatus status) {
        jdbc.update("update orders.orders set status = ?, version = version + 1 where id = ?", status.name(), orderId);
    }

    protected Order read(long orderId) {
        return tx().execute(s -> orders.findById(orderId).orElseThrow());
    }

    protected Claim readClaim(long claimId) {
        return claims.findById(claimId).orElseThrow();
    }

    protected Map<String, Object> claimRow(long claimId) {
        return jdbc.queryForMap("select status, failure_code, next_attempt_at, attempt_count, payment_id, expected_refund_amount, decision_reason, "
            + "decided_by_member_id, decided_at, decision_failure_code, version from orders.claim where id = ?", claimId);
    }

    protected Map<String, Object> orderRow(long orderId) {
        return jdbc.queryForMap("select status, version, shipped_at, delivered_at from orders.orders where id = ?", orderId);
    }

    protected List<Map<String, Object>> decisions(long claimId) {
        return jdbc.queryForList("select kind, previous_failure_code, decided_by_member_id, reason from orders.claim_decision where claim_id = ?", claimId);
    }

    protected List<Map<String, Object>> adminHistories(long orderId) {
        return jdbc.queryForList("select from_status, to_status, changed_by_id, reason from orders.order_status_history where order_id = ? "
            + "and changed_by_type = 'ADMIN'", orderId);
    }

    protected boolean holdingCancellationExists(long orderId) {
        return Boolean.TRUE.equals(tx().execute(s -> claims.existsFulfillmentHoldingCancellation(orderId)));
    }

    /** 출고 보류 세 사본 — 도메인 판정(이 클레임) · 클레임 존재 질의 · 지연 후보 질의(주문). */
    protected void assertFulfillmentHold(Seeded seeded, boolean held) {
        assertThat(readClaim(seeded.claim().id()).holdsFulfillment()).as("Claim#holdsFulfillment").isEqualTo(held);
        assertOrderHold(seeded.claim().orderId(), seeded.approvedAt(), held);
    }

    /** 주문 단위 보류 두 사본 — 존재 질의와 지연 후보 질의(주문을 잠시 상품 준비중으로 두고 그 주문의 승인 시각 한 점만 읽는다). */
    protected void assertOrderHold(long orderId, Instant approvedAt, boolean held) {
        assertThat(holdingCancellationExists(orderId)).as("existsFulfillmentHoldingCancellation").isEqualTo(held);
        Map<String, Object> before = orderRow(orderId);
        jdbc.update("update orders.orders set status = 'PREPARING' where id = ?", orderId);
        try {
            OrderOverdueFulfillmentQuery query = new OrderOverdueFulfillmentQuery(approvedAt, approvedAt.plus(1, ChronoUnit.MICROS), 1);
            List<Long> candidates = tx().execute(s -> overdue.findCandidates(query, 1)).stream()
                .map(OrderOverdueFulfillmentQueryPort.CandidateQueryResult::orderId).toList();
            assertThat(candidates).as("지연 출고 후보").isEqualTo(held ? List.of() : List.of(orderId));
        } finally {
            jdbc.update("update orders.orders set status = ? where id = ?", before.get("status"), orderId);
        }
    }

    protected static void assertCode(Runnable call, OrderErrorCode code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(OrderException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo(code));
    }

    protected void assertSettlementDecision(long claimId) {
        assertThat(decisions(claimId)).singleElement().satisfies(decision -> {
            assertThat(decision.get("kind")).isEqualTo("ORDER_SETTLEMENT");
            assertThat(decision.get("previous_failure_code")).isEqualTo(Claim.ORDER_STATUS_UNEXPECTED);
            assertThat(((Number) decision.get("decided_by_member_id")).longValue()).isEqualTo(ADMIN);
            assertThat(decision.get("reason")).isEqualTo(REASON);
        });
    }

    private void assertAdminHistory(long orderId, OrderStatus from, OrderStatus to) {
        assertThat(adminHistories(orderId)).singleElement().satisfies(history -> {
            assertThat(history.get("from_status")).isEqualTo(from.name());
            assertThat(history.get("to_status")).isEqualTo(to.name());
            assertThat(((Number) history.get("changed_by_id")).longValue()).isEqualTo(ADMIN);
            assertThat(history.get("reason")).isEqualTo(REASON);
        });
    }

    @Test
    void keepOrderReleasesFulfillmentHoldInAllThreeCopies() {
        Seeded seeded = unsettledPartialCancellation(OrderStatus.PAID);
        Claim unsettled = seeded.claim();
        assertFulfillmentHold(seeded, true);
        Map<String, Object> orderBefore = orderRow(unsettled.orderId());

        ClaimOrderSettlementPreviewInfo preview = settlement.preview(unsettled.id());
        assertThat(preview.settleable()).isTrue();
        assertThat(preview.action()).isEqualTo(Action.KEEP_ORDER);
        assertThat(preview.version()).isEqualTo(unsettled.version());
        assertThat(preview.orderStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(preview.notices()).containsExactly(Notice.REMAINING_QUANTITY_SHIPS);
        assertThat(preview.refundCheck().matched()).isTrue();
        assertThat(preview.refundCheck().settledRefund()).isEqualTo(krw(5_000));

        Claim saved = settlement.settle(unsettled.id(), preview.version(), preview.orderStatus(), Action.KEEP_ORDER, REASON, ADMIN);

        assertThat(saved.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(readClaim(unsettled.id())).isEqualTo(saved);
        // 환불 기록 뒤 재고 복원 대기 + 결정의 직전 실패 코드 — ck_claim_cancellation_next_attempt · ck_claim_admin_decision 을 통과한다
        Map<String, Object> row = claimRow(unsettled.id());
        assertThat(row).containsEntry("status", "REFUNDED").containsEntry("failure_code", null).containsEntry("decision_reason", REASON)
            .containsEntry("decision_failure_code", Claim.ORDER_STATUS_UNEXPECTED);
        assertThat(row.get("next_attempt_at")).isNotNull();
        assertThat(((Number) row.get("attempt_count")).intValue()).isZero();
        assertSettlementDecision(unsettled.id());
        assertThat(orderRow(unsettled.orderId())).as("결제 완료 유지 — 주문을 쓰지 않는다").isEqualTo(orderBefore);
        assertThat(adminHistories(unsettled.orderId())).isEmpty();
        assertFulfillmentHold(seeded, false);
    }

    @Test
    void resumeOrderReturnsToPaidWithOneAdminHistoryAndReleasesHold() {
        Seeded seeded = unsettledPartialCancellation(OrderStatus.CANCEL_REQUESTED);
        Claim unsettled = seeded.claim();
        assertFulfillmentHold(seeded, true);

        ClaimOrderSettlementPreviewInfo preview = settlement.preview(unsettled.id());
        assertThat(List.<Object>of(preview.action(), preview.orderStatus(), preview.nextOrderStatus()))
            .containsExactly(Action.RESUME_ORDER, OrderStatus.CANCEL_REQUESTED, OrderStatus.PAID);
        Claim saved = settlement.settle(unsettled.id(), unsettled.version(), OrderStatus.CANCEL_REQUESTED, Action.RESUME_ORDER, REASON, ADMIN);

        assertThat(saved.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(read(unsettled.orderId()).status()).isEqualTo(OrderStatus.PAID);
        assertAdminHistory(unsettled.orderId(), OrderStatus.CANCEL_REQUESTED, OrderStatus.PAID);
        assertSettlementDecision(unsettled.id());
        assertFulfillmentHold(seeded, false);
    }

    @Test
    void cancelOrderWritesOneAdminHistoryAndReleasesHold() {
        Seeded seeded = unsettledWholeCancellation(OrderStatus.MAKING);
        Claim unsettled = seeded.claim();
        assertFulfillmentHold(seeded, true);

        assertThat(settlement.preview(unsettled.id()).action()).isEqualTo(Action.CANCEL_ORDER);
        Claim saved = settlement.settle(unsettled.id(), unsettled.version(), OrderStatus.MAKING, Action.CANCEL_ORDER, REASON, ADMIN);

        assertThat(saved.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(read(unsettled.orderId()).status()).isEqualTo(OrderStatus.CANCELED);
        assertAdminHistory(unsettled.orderId(), OrderStatus.MAKING, OrderStatus.CANCELED);
        assertSettlementDecision(unsettled.id());
        assertFulfillmentHold(seeded, false);
    }

    /** 같은 주문의 정리 불가 취소 2건 — 첫 정리(취소 완료)는 이 취소만 다뤄 보류가 남고, 둘째는 취소 완료 유지로 돈 대조(5,000 + 23,000 = 28,000)를 통과한다. */
    @Test
    void twoUnsettledCancellationsSettleOneByOne() {
        PaidOrder order = paidOrder();
        Claim first = unsettledClaim(order, Map.of(), Map.of(order.itemId(1), 1));
        Claim second = unsettledClaim(order, Map.of(order.itemId(1), 1), Map.of(order.itemId(0), 2));
        assertThat(List.of(first.expectedRefund(), second.expectedRefund())).containsExactly(krw(5_000), krw(23_000));

        ClaimOrderSettlementPreviewInfo firstPreview = settlement.preview(first.id());
        assertThat(firstPreview.action()).isEqualTo(Action.CANCEL_ORDER);
        assertThat(firstPreview.notices()).containsExactly(Notice.OTHER_UNSETTLED_CANCELLATION);
        settlement.settle(first.id(), first.version(), OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN);

        assertThat(read(order.id()).status()).isEqualTo(OrderStatus.CANCELED);
        assertThat(readClaim(first.id()).holdsFulfillment()).isFalse();
        assertThat(readClaim(second.id()).holdsFulfillment()).as("남은 정리 불가 취소").isTrue();
        assertOrderHold(order.id(), order.approvedAt(), true);

        ClaimOrderSettlementPreviewInfo secondPreview = settlement.preview(second.id());
        assertThat(secondPreview.action()).isEqualTo(Action.KEEP_ORDER);
        assertThat(secondPreview.notices()).isEmpty();
        assertThat(secondPreview.refundCheck().settledRefund()).isEqualTo(krw(28_000));
        assertThat(secondPreview.refundCheck().matched()).isTrue();
        settlement.settle(second.id(), second.version(), OrderStatus.CANCELED, Action.KEEP_ORDER, REASON, ADMIN);

        assertThat(read(order.id()).status()).isEqualTo(OrderStatus.CANCELED);
        assertThat(readClaim(second.id()).status()).isEqualTo(Claim.Status.REFUNDED);
        assertOrderHold(order.id(), order.approvedAt(), false);
        assertAdminHistory(order.id(), OrderStatus.PAID, OrderStatus.CANCELED);
        assertSettlementDecision(first.id());
        assertSettlementDecision(second.id());
    }

    @Test
    void closeWithoutRestockCompletesClaimAndKeepsShippedOrder() {
        Seeded seeded = unsettledWholeCancellation(OrderStatus.DELIVERED);
        Claim unsettled = seeded.claim();
        Instant shippedAt = Instant.now().minus(Duration.ofDays(2)).truncatedTo(ChronoUnit.MICROS);
        jdbc.update("update orders.orders set shipped_at = ?, delivered_at = ?, version = version + 1 where id = ?", Timestamp.from(shippedAt),
            Timestamp.from(shippedAt.plus(Duration.ofDays(1))), unsettled.orderId());
        Map<String, Object> orderBefore = orderRow(unsettled.orderId());

        ClaimOrderSettlementPreviewInfo preview = settlement.preview(unsettled.id());
        assertThat(preview.action()).isEqualTo(Action.CLOSE_WITHOUT_RESTOCK);
        assertThat(preview.restoresStock()).isFalse();
        assertThat(preview.notices()).containsExactly(Notice.RETRIEVE_SHIPPED_GOODS);

        Claim saved = settlement.settle(unsettled.id(), unsettled.version(), OrderStatus.DELIVERED, Action.CLOSE_WITHOUT_RESTOCK, REASON, ADMIN);

        assertThat(saved.status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(claimRow(unsettled.id())).containsEntry("status", "COMPLETED").containsEntry("next_attempt_at", null).containsEntry("failure_code", null)
            .containsEntry("decision_failure_code", Claim.ORDER_STATUS_UNEXPECTED);
        assertSettlementDecision(unsettled.id());
        assertThat(orderRow(unsettled.orderId())).as("출고된 주문은 그대로 — 재고도 복원하지 않는다").isEqualTo(orderBefore);
        assertThat(adminHistories(unsettled.orderId())).isEmpty();
        assertThat(readClaim(unsettled.id()).holdsFulfillment()).isFalse();
    }

    /** 상품 준비중의 일부 수량은 막는다(출고 묶음이 수량을 스냅숏했다) — 미리보기는 판정 불가, 실행은 409 ORDER_074 이고 저장 0건이다. */
    @Test
    void preparingPartialIsNotDecidableAndWritesNothing() {
        Claim unsettled = unsettledPartialCancellation(OrderStatus.PREPARING).claim();
        Map<String, Object> claimBefore = claimRow(unsettled.id());
        Map<String, Object> orderBefore = orderRow(unsettled.orderId());

        ClaimOrderSettlementPreviewInfo preview = settlement.preview(unsettled.id());
        assertThat(preview.blocker()).isEqualTo(ClaimOrderSettlementPreviewInfo.Blocker.ORDER_NOT_SETTLEABLE);
        assertThat(preview.action()).isNull();
        assertCode(() -> settlement.settle(unsettled.id(), unsettled.version(), OrderStatus.PREPARING, Action.KEEP_ORDER, REASON, ADMIN),
            OrderErrorCode.CLAIM_ORDER_SETTLEMENT_NOT_DECIDABLE);

        assertThat(claimRow(unsettled.id())).isEqualTo(claimBefore);
        assertThat(orderRow(unsettled.orderId())).isEqualTo(orderBefore);
        assertThat(decisions(unsettled.id())).isEmpty();
        assertThat(adminHistories(unsettled.orderId())).isEmpty();
    }

    @Test
    void refundTotalMismatchWritesNothing() {
        Claim unsettled = unsettledPartialCancellation(OrderStatus.PAID).claim();
        // 기록된 환불액이 남은 수량 기준 산식과 1,000 어긋난다 — 저장된 값은 사람이 고치지 않는다(런북)
        jdbc.update("update orders.claim set expected_refund_amount = 4000 where id = ?", unsettled.id());
        Map<String, Object> claimBefore = claimRow(unsettled.id());
        Map<String, Object> orderBefore = orderRow(unsettled.orderId());

        ClaimOrderSettlementPreviewInfo preview = settlement.preview(unsettled.id());
        assertThat(preview.blocker()).isEqualTo(ClaimOrderSettlementPreviewInfo.Blocker.REFUND_TOTAL_MISMATCH);
        assertThat(preview.refundCheck().matched()).isFalse();
        assertCode(() -> settlement.settle(unsettled.id(), unsettled.version(), OrderStatus.PAID, Action.KEEP_ORDER, REASON, ADMIN),
            OrderErrorCode.CLAIM_ORDER_SETTLEMENT_REFUND_MISMATCH);

        assertThat(claimRow(unsettled.id())).isEqualTo(claimBefore);
        assertThat(orderRow(unsettled.orderId())).isEqualTo(orderBefore);
        assertThat(decisions(unsettled.id())).isEmpty();
        assertThat(adminHistories(unsettled.orderId())).isEmpty();
    }

    @Test
    void staleOrRepeatedSettlementChangesNothing() {
        Claim unsettled = unsettledWholeCancellation(OrderStatus.PAID).claim();

        assertCode(() -> settlement.settle(unsettled.id(), unsettled.version() + 1, OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN),
            OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        assertCode(() -> settlement.settle(unsettled.id(), unsettled.version(), OrderStatus.PAID, Action.KEEP_ORDER, REASON, ADMIN),
            OrderErrorCode.CLAIM_ORDER_SETTLEMENT_ACTION_CHANGED);
        // 같은 정리 방법 이름이어도 화면이 본 주문 상태가 다르면 받지 않는다
        assertCode(() -> settlement.settle(unsettled.id(), unsettled.version(), OrderStatus.CANCEL_REQUESTED, Action.CANCEL_ORDER, REASON, ADMIN),
            OrderErrorCode.CLAIM_ORDER_SETTLEMENT_ACTION_CHANGED);
        assertThat(readClaim(unsettled.id())).isEqualTo(unsettled);
        assertThat(decisions(unsettled.id())).isEmpty();

        Claim saved = settlement.settle(unsettled.id(), unsettled.version(), OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN);
        // 같은 화면으로 다시 보내면 버전이 올라 037, 새 버전이어도 정리 불가 취소가 아니라 041 — 정리는 한 번뿐이다
        assertCode(() -> settlement.settle(unsettled.id(), unsettled.version(), OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN),
            OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        assertCode(() -> settlement.settle(unsettled.id(), saved.version(), OrderStatus.CANCELED, Action.CANCEL_ORDER, REASON, ADMIN),
            OrderErrorCode.CLAIM_DECISION_NOT_ALLOWED);
        assertThat(readClaim(unsettled.id())).isEqualTo(saved);
        assertThat(decisions(unsettled.id())).hasSize(1);
        assertThat(adminHistories(unsettled.orderId())).hasSize(1);
    }
}
