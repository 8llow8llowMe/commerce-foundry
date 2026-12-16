package com.commercefoundry.domainlayer.order.support;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.order.application.command.OrderOverdueFulfillmentQuery;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.ClaimOrderSettlementInfo;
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
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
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
 * <p>주문 항목은 SKU 101 × 2(10,000) · SKU 102 × 1(5,000), 배송비 3,000 — 결제 총액 28,000. 테스트 값은 모두 가짜다.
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

    /** 정리 불가 취소 한 건 — 주문 · 결제 완료 기록(승인 시각은 주문마다 다르다) · 클레임(환불 기록 뒤 ORDER_STATUS_UNEXPECTED) · 승인 시각. */
    protected record Seeded(Claim claim, Instant approvedAt) {
    }

    protected TransactionTemplate tx() {
        return new TransactionTemplate(transactionManager);
    }

    /** 결제 완료(결제 완료 기록 포함) 주문에 전량 취소 환불이 기록됐는데 주문을 정리하지 못해 클레임이 정리 불가로 닫힌 상태. 주문은 {@code status} 로 둔다. */
    protected Seeded unsettledWholeCancellation(OrderStatus status) {
        return unsettled(status, null);
    }

    /** 같은 상태의 SKU 102 × 1 부분 취소(환불 5,000). */
    protected Seeded unsettledPartialCancellation(OrderStatus status) {
        return unsettled(status, 1);
    }

    private Seeded unsettled(OrderStatus status, Integer partialQuantity) {
        long id = IDS.incrementAndGet();
        Instant approvedAt = APPROVED_BASE.plusSeconds(id);
        Order order = Order.place(id, MEMBER, domesticQuote(quoteLine(101, 10_000, 2), quoteLine(102, 5_000, 1)), IDS::incrementAndGet, address("KR"),
            IDS.incrementAndGet(), Instant.now().plusSeconds(600));
        long paymentId = IDS.incrementAndGet();
        Claim claim = tx().execute(s -> {
            orders.insert(order, OrderStatusHistory.created(IDS.incrementAndGet(), order));
            Order paid = new Order(order.id(), order.memberId(), OrderStatus.PAID, order.quote(), order.itemIds(), order.shippingAddress(),
                order.stockReservationId(), order.paymentDueAt(), null, null, null, 1L);
            payments.insert(OrderPayment.paid(IDS.incrementAndGet(), paid, paymentId, order.quote().totalAmount(), approvedAt, UUID.randomUUID()));
            Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
            Claim requested;
            if (partialQuantity == null) {
                requested = Claim.requestCancellation(IDS.incrementAndGet(), paid, paymentId, order.quote().totalAmount(), OrderCancelReason.ORDER_MISTAKE,
                    IDS::incrementAndGet, now, Duration.ofMinutes(2));
            } else {
                Map<Long, Integer> quantities = Map.of(order.itemIds().get(1), partialQuantity);
                Money refund = CancellationRefundPolicy.refund(paid, Map.of(), quantities).toMoney();
                requested = Claim.requestCancellation(IDS.incrementAndGet(), paid, UUID.randomUUID(), quantities, paymentId, refund,
                    OrderCancelReason.ORDER_MISTAKE, IDS::incrementAndGet, now, Duration.ofMinutes(2));
            }
            Claim stored = claims.insert(requested);
            return claims.update(claims.update(stored.markRefunded(now)).failRestoration(Claim.ORDER_STATUS_UNEXPECTED));
        });
        setOrderStatus(id, status);
        return new Seeded(claim, approvedAt);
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

    /** 출고 보류 세 사본 — 도메인 판정 · 클레임 존재 질의 · 지연 후보 질의(주문을 잠시 상품 준비중으로 두고 그 주문의 승인 시각 한 점만 읽는다). */
    protected void assertFulfillmentHold(Seeded seeded, boolean held) {
        Claim claim = seeded.claim();
        assertThat(readClaim(claim.id()).holdsFulfillment()).as("Claim#holdsFulfillment").isEqualTo(held);
        assertThat(holdingCancellationExists(claim.orderId())).as("existsFulfillmentHoldingCancellation").isEqualTo(held);
        Map<String, Object> before = orderRow(claim.orderId());
        jdbc.update("update orders.orders set status = 'PREPARING' where id = ?", claim.orderId());
        try {
            OrderOverdueFulfillmentQuery query = new OrderOverdueFulfillmentQuery(seeded.approvedAt(), seeded.approvedAt().plus(1, ChronoUnit.MICROS), 1);
            List<Long> candidates = tx().execute(s -> overdue.findCandidates(query, 1)).stream()
                .map(OrderOverdueFulfillmentQueryPort.CandidateQueryResult::orderId).toList();
            assertThat(candidates).as("지연 출고 후보").isEqualTo(held ? List.of() : List.of(claim.orderId()));
        } finally {
            jdbc.update("update orders.orders set status = ? where id = ?", before.get("status"), claim.orderId());
        }
    }

    protected boolean holdingCancellationExists(long orderId) {
        return Boolean.TRUE.equals(tx().execute(s -> claims.existsFulfillmentHoldingCancellation(orderId)));
    }

    protected static void assertCode(Runnable call, OrderErrorCode code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(OrderException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo(code));
    }

    private void assertSettlementDecision(long claimId) {
        assertThat(decisions(claimId)).singleElement().satisfies(decision -> {
            assertThat(decision.get("kind")).isEqualTo("ORDER_SETTLEMENT");
            assertThat(decision.get("previous_failure_code")).isEqualTo(Claim.ORDER_STATUS_UNEXPECTED);
            assertThat(((Number) decision.get("decided_by_member_id")).longValue()).isEqualTo(ADMIN);
            assertThat(decision.get("reason")).isEqualTo(REASON);
        });
    }

    @Test
    void keepOrderReleasesFulfillmentHoldInAllThreeCopies() {
        Seeded seeded = unsettledPartialCancellation(OrderStatus.PAID);
        Claim unsettled = seeded.claim();
        assertFulfillmentHold(seeded, true);
        Map<String, Object> orderBefore = orderRow(unsettled.orderId());

        ClaimOrderSettlementInfo preview = settlement.preview(unsettled.id());
        assertThat(preview.settleable()).isTrue();
        assertThat(preview.action()).isEqualTo(Action.KEEP_ORDER);
        assertThat(preview.version()).isEqualTo(unsettled.version());
        assertThat(preview.notices()).containsExactly(Notice.REMAINING_QUANTITY_SHIPS);
        assertThat(preview.refundCheck().matched()).isTrue();
        assertThat(preview.refundCheck().settledRefund()).isEqualTo(Money.of(5_000, CurrencyCode.KRW));

        Claim saved = settlement.settle(unsettled.id(), preview.version(), Action.KEEP_ORDER, REASON, ADMIN);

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
    void cancelOrderWritesOneAdminHistoryAndReleasesHold() {
        Seeded seeded = unsettledWholeCancellation(OrderStatus.MAKING);
        Claim unsettled = seeded.claim();
        assertFulfillmentHold(seeded, true);

        assertThat(settlement.preview(unsettled.id()).action()).isEqualTo(Action.CANCEL_ORDER);
        Claim saved = settlement.settle(unsettled.id(), unsettled.version(), Action.CANCEL_ORDER, REASON, ADMIN);

        assertThat(saved.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(read(unsettled.orderId()).status()).isEqualTo(OrderStatus.CANCELED);
        assertThat(adminHistories(unsettled.orderId())).singleElement().satisfies(history -> {
            assertThat(history.get("from_status")).isEqualTo("MAKING");
            assertThat(history.get("to_status")).isEqualTo("CANCELED");
            assertThat(((Number) history.get("changed_by_id")).longValue()).isEqualTo(ADMIN);
            assertThat(history.get("reason")).isEqualTo(REASON);
        });
        assertSettlementDecision(unsettled.id());
        assertThat(holdingCancellationExists(unsettled.orderId())).isFalse();
        assertThat(readClaim(unsettled.id()).holdsFulfillment()).isFalse();
    }

    @Test
    void closeWithoutRestockCompletesClaimAndKeepsShippedOrder() {
        Seeded seeded = unsettledWholeCancellation(OrderStatus.DELIVERED);
        Claim unsettled = seeded.claim();
        Instant shippedAt = Instant.now().minus(Duration.ofDays(2)).truncatedTo(ChronoUnit.MICROS);
        jdbc.update("update orders.orders set shipped_at = ?, delivered_at = ?, version = version + 1 where id = ?", Timestamp.from(shippedAt),
            Timestamp.from(shippedAt.plus(Duration.ofDays(1))), unsettled.orderId());
        Map<String, Object> orderBefore = orderRow(unsettled.orderId());

        ClaimOrderSettlementInfo preview = settlement.preview(unsettled.id());
        assertThat(preview.action()).isEqualTo(Action.CLOSE_WITHOUT_RESTOCK);
        assertThat(preview.restoresStock()).isFalse();
        assertThat(preview.notices()).containsExactly(Notice.RETRIEVE_SHIPPED_GOODS);

        Claim saved = settlement.settle(unsettled.id(), unsettled.version(), Action.CLOSE_WITHOUT_RESTOCK, REASON, ADMIN);

        assertThat(saved.status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(claimRow(unsettled.id())).containsEntry("status", "COMPLETED").containsEntry("next_attempt_at", null).containsEntry("failure_code", null)
            .containsEntry("decision_failure_code", Claim.ORDER_STATUS_UNEXPECTED);
        assertSettlementDecision(unsettled.id());
        assertThat(orderRow(unsettled.orderId())).as("출고된 주문은 그대로 — 재고도 복원하지 않는다").isEqualTo(orderBefore);
        assertThat(adminHistories(unsettled.orderId())).isEmpty();
        assertThat(readClaim(unsettled.id()).holdsFulfillment()).isFalse();
    }

    @Test
    void refundTotalMismatchWritesNothing() {
        Claim unsettled = unsettledPartialCancellation(OrderStatus.PAID).claim();
        // 기록된 환불액이 남은 수량 기준 산식과 1,000 어긋난다 — 저장된 값은 사람이 고치지 않는다(런북)
        jdbc.update("update orders.claim set expected_refund_amount = 4000 where id = ?", unsettled.id());
        Map<String, Object> claimBefore = claimRow(unsettled.id());
        Map<String, Object> orderBefore = orderRow(unsettled.orderId());

        ClaimOrderSettlementInfo preview = settlement.preview(unsettled.id());
        assertThat(preview.settleable()).isFalse();
        assertThat(preview.refundCheck().matched()).isFalse();
        assertCode(() -> settlement.settle(unsettled.id(), unsettled.version(), Action.KEEP_ORDER, REASON, ADMIN),
            OrderErrorCode.CLAIM_ORDER_SETTLEMENT_REFUND_MISMATCH);

        assertThat(claimRow(unsettled.id())).isEqualTo(claimBefore);
        assertThat(orderRow(unsettled.orderId())).isEqualTo(orderBefore);
        assertThat(decisions(unsettled.id())).isEmpty();
        assertThat(adminHistories(unsettled.orderId())).isEmpty();
    }

    @Test
    void staleOrRepeatedSettlementChangesNothing() {
        Claim unsettled = unsettledWholeCancellation(OrderStatus.PAID).claim();

        assertCode(() -> settlement.settle(unsettled.id(), unsettled.version() + 1, Action.CANCEL_ORDER, REASON, ADMIN),
            OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        assertCode(() -> settlement.settle(unsettled.id(), unsettled.version(), Action.KEEP_ORDER, REASON, ADMIN),
            OrderErrorCode.CLAIM_ORDER_SETTLEMENT_ACTION_CHANGED);
        assertThat(readClaim(unsettled.id())).isEqualTo(unsettled);
        assertThat(decisions(unsettled.id())).isEmpty();

        Claim saved = settlement.settle(unsettled.id(), unsettled.version(), Action.CANCEL_ORDER, REASON, ADMIN);
        // 같은 화면으로 다시 보내면 버전이 올라 037, 새 버전이어도 정리 불가 취소가 아니라 041 — 정리는 한 번뿐이다
        assertCode(() -> settlement.settle(unsettled.id(), unsettled.version(), Action.CANCEL_ORDER, REASON, ADMIN),
            OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        assertCode(() -> settlement.settle(unsettled.id(), saved.version(), Action.CANCEL_ORDER, REASON, ADMIN), OrderErrorCode.CLAIM_DECISION_NOT_ALLOWED);
        assertThat(readClaim(unsettled.id())).isEqualTo(saved);
        assertThat(decisions(unsettled.id())).hasSize(1);
        assertThat(adminHistories(unsettled.orderId())).hasSize(1);
    }
}
