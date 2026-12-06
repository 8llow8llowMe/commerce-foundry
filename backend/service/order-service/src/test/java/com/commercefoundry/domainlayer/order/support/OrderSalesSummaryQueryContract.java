package com.commercefoundry.domainlayer.order.support;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.HS_CODE;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.WEIGHT_GRAMS;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.order.application.command.OrderSalesSummaryCommand;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.OrderSalesSummaryInfo;
import com.commercefoundry.domainlayer.order.application.port.out.OrderPaymentRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderSalesSummaryQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesProductQueryResult;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderSalesSummaryProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderCustomOptions;
import com.commercefoundry.domainlayer.order.domain.model.OrderPayment;
import com.commercefoundry.domainlayer.order.domain.model.OrderQuote;
import com.commercefoundry.domainlayer.order.domain.model.OrderQuoteLine;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusHistory;
import com.commercefoundry.domainlayer.order.domain.model.ShippingFeeQuote;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.shared.commerce.ShippingScope;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * H2 · PostgreSQL 에서 같게 확인하는 리포트용 주문 매출 집계 계약 (#220) — 실제 Processor(읽기 전용 REPEATABLE_READ 트랜잭션) · QueryDSL 집계 · DB 다.
 * 완료 기준 "집계 수치가 주문 · 결제 데이터와 맞는다"를 손으로 계산한 기대값과 맞춘다.
 *
 * <p>테스트 데이터는 커밋되고 지우지 않는다 — {@link #window()}가 배정하는 기준 시각은 40일씩 떨어져 있어 시험마다 집계 구간이 겹치지 않는다.
 * 국내 배송비는 3,000(무료배송 없음), 해외는 기본료 5,000 + 무게 요금 20,000 = 25,000 이다(통화 단위 그대로). 값은 모두 가짜다.
 */
public abstract class OrderSalesSummaryQueryContract {
    private static final AtomicLong IDS = new AtomicLong(1_990_000);
    private static final AtomicLong WINDOWS = new AtomicLong();
    private static final Instant BASE = Instant.parse("2025-01-01T00:00:00Z");
    private static final CurrencyCode KRW = CurrencyCode.KRW;
    private static final CurrencyCode USD = CurrencyCode.USD;
    private static final ShippingScope DOMESTIC = ShippingScope.DOMESTIC;
    private static final ShippingScope INTERNATIONAL = ShippingScope.INTERNATIONAL;

    @Autowired protected OrderRepositoryPort orders;
    @Autowired protected OrderPaymentRepositoryPort payments;
    @Autowired protected OrderSalesSummaryQueryPort port;
    @Autowired protected OrderSalesSummaryProcessor processor;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected PlatformTransactionManager transactionManager;

    /** 결제 승인 시각 구간 {@code [from, to)} — 시험마다 40일씩 떨어진 하루다. */
    protected record Window(Instant from, Instant to) {
    }

    protected static Window window() {
        Instant from = BASE.plus(Duration.ofDays(40 * WINDOWS.incrementAndGet()));
        return new Window(from, from.plus(Duration.ofDays(1)));
    }

    protected TransactionTemplate tx() {
        return new TransactionTemplate(transactionManager);
    }

    protected OrderSalesSummaryInfo summarize(Window window) {
        return processor.summarize(new OrderSalesSummaryCommand(window.from(), window.to()));
    }

    protected static Money krw(long amount) {
        return Money.of(amount, KRW);
    }

    protected static Money usd(long amount) {
        return Money.of(amount, USD);
    }

    /** 주문서 줄 — 상품 아이디 · 이름을 SKU 와 따로 정한다(같은 상품의 다른 SKU · 이름이 바뀐 상품). */
    protected static OrderQuoteLine line(long skuId, long productId, String productName, Money unitPrice, int quantity) {
        return OrderQuoteLine.of(skuId, productId, productName, "옵션" + skuId, unitPrice, quantity, OrderCustomOptions.empty(), false, WEIGHT_GRAMS, HS_CODE);
    }

    /** 통화 · 배송 범위를 고른 주문서 — 국내는 KR · 배송비 3,000, 해외는 US · 배송비 25,000(기본료 5,000 + 무게 요금 20,000). */
    protected static OrderQuote quote(CurrencyCode currency, ShippingScope scope, OrderQuoteLine... lines) {
        Money itemsAmount = Stream.of(lines).map(OrderQuoteLine::lineAmount).reduce(Money.zero(currency), Money::plus);
        ShippingFeeQuote fee;
        if (scope == DOMESTIC) {
            fee = new ShippingFeeQuote(Money.of(3_000, currency), Money.of(3_000, currency), false, Money.zero(currency), null, null, 3L, DOMESTIC,
                null, null, null);
        } else {
            int weight = Stream.of(lines).mapToInt(line -> line.weightGrams() * line.quantity()).sum();
            fee = new ShippingFeeQuote(Money.of(25_000, currency), Money.of(5_000, currency), false, Money.zero(currency), null, null, 4L, INTERNATIONAL,
                "북미", Money.of(20_000, currency), weight);
        }
        return new OrderQuote(currency, List.of(lines), itemsAmount, fee, itemsAmount.plus(fee.shippingFee()), scope == DOMESTIC ? "KR" : "US");
    }

    private Order place(OrderQuote quote) {
        return Order.place(IDS.incrementAndGet(), 7, quote, IDS::incrementAndGet, address(quote.countryCode()), IDS.incrementAndGet(),
            Instant.now().plusSeconds(600));
    }

    /** 결제 대기 주문만 둔다(결제 완료 기록 없음). */
    protected long placedOrder(OrderQuote quote) {
        Order placed = place(quote);
        tx().executeWithoutResult(s -> orders.insert(placed, OrderStatusHistory.created(IDS.incrementAndGet(), placed)));
        return placed.id();
    }

    /** {@code approvedAt} 에 결제 완료 기록(PAID)을 남긴 주문 — 그 뒤 지금 상태를 {@code currentStatus} 로 옮겨 둔다(코호트는 현재 상태와 무관해야 한다). */
    protected long paidOrder(OrderQuote quote, Instant approvedAt, OrderStatus currentStatus) {
        Order placed = place(quote);
        tx().executeWithoutResult(s -> {
            orders.insert(placed, OrderStatusHistory.created(IDS.incrementAndGet(), placed));
            Order paid = new Order(placed.id(), placed.memberId(), OrderStatus.PAID, placed.quote(), placed.itemIds(), placed.shippingAddress(),
                placed.stockReservationId(), placed.paymentDueAt(), null, null, null, 1L);
            payments.insert(OrderPayment.paid(IDS.incrementAndGet(), paid, IDS.incrementAndGet(), quote.totalAmount(), approvedAt, UUID.randomUUID()));
            jdbc.update("update orders.orders set status = ?, version = version + 1 where id = ?", currentStatus.name(), placed.id());
        });
        return placed.id();
    }

    /** 결제 반영 거절 기록(PAID 아님) — 승인 시각이 구간 안이어도 코호트가 아니다. */
    protected void rejectedRecord(long orderId, Money totalAmount, Instant approvedAt, OrderPayment.Result result) {
        tx().executeWithoutResult(s -> payments.insert(OrderPayment.rejected(IDS.incrementAndGet(), orderId, IDS.incrementAndGet(), 7, totalAmount, approvedAt,
            result, UUID.randomUUID())));
    }

    /**
     * 클레임 헤더 한 줄 — 상태별 check 제약({@code ck_claim_*})을 지키는 최소 값으로 바로 넣는다. 집계는 헤더만 읽어 항목은 두지 않는다.
     * 승인 이후 반품(APPROVED · REFUNDED · COMPLETED · REFUND_FAILED · RESTORATION_FAILED)은 승인 칸을, 실패 상태는 실패 코드를 채운다.
     */
    protected void claim(long orderId, Claim.Type type, Claim.Status status, Long refundAmount, CurrencyCode refundCurrency) {
        claim(orderId, type, status, refundAmount, refundCurrency, Instant.now());
    }

    private void claim(long orderId, Claim.Type type, Claim.Status status, Long refundAmount, CurrencyCode refundCurrency, Instant recordedAt) {
        boolean cancellation = type == Claim.Type.CANCELLATION;
        boolean approvedReturn = !cancellation && status != Claim.Status.REQUESTED && status != Claim.Status.REJECTED;
        boolean waiting = cancellation
            ? status == Claim.Status.REQUESTED || status == Claim.Status.REFUNDED
            : status == Claim.Status.APPROVED || status == Claim.Status.REFUNDED;
        boolean failed = status == Claim.Status.REFUND_FAILED || status == Claim.Status.RESTORATION_FAILED;
        Timestamp recordedTimestamp = Timestamp.from(recordedAt);
        jdbc.update("""
            insert into orders.claim (id, created_at, updated_at, order_id, request_key, type, status, expected_refund_amount, expected_refund_currency,
                payment_id, attempt_count, next_attempt_at, failure_code, approved_at, approved_by_member_id, restock, deduction_amount, return_fault, version)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, 0)
            """,
            IDS.incrementAndGet(), recordedTimestamp, recordedTimestamp, orderId, UUID.randomUUID(), type.name(), status.name(), refundAmount,
            refundAmount == null ? null : refundCurrency.name(),
            cancellation || approvedReturn ? Long.valueOf(IDS.incrementAndGet()) : null,
            waiting ? recordedTimestamp : null, failed ? "PAYMENT_017" : null,
            approvedReturn ? recordedTimestamp : null, approvedReturn ? Long.valueOf(9L) : null, approvedReturn ? Boolean.TRUE : null, approvedReturn ? Long.valueOf(0L) : null,
            approvedReturn ? "SELLER" : null);
    }

    @Test
    void cohortIsPaidApprovalTimeHalfOpenWindowRegardlessOfCurrentStatus() {
        Window w = window();
        // 구간 시작(포함) — 지금은 배송 중
        long shipped = paidOrder(quote(KRW, DOMESTIC, line(101, 7101, "상품101", krw(10_000), 2)), w.from(), OrderStatus.SHIPPING);
        // 구간 끝 1µs 전(포함) — 지금은 구매 확정
        paidOrder(quote(KRW, DOMESTIC, line(102, 7102, "상품102", krw(5_000), 1)), w.to().minusNanos(1_000), OrderStatus.PURCHASE_CONFIRMED);
        // 구간 끝(제외) · 구간 시작 1µs 전(제외)
        paidOrder(quote(KRW, DOMESTIC, line(103, 7103, "상품103", krw(70_000), 1)), w.to(), OrderStatus.PAID);
        paidOrder(quote(KRW, DOMESTIC, line(104, 7104, "상품104", krw(80_000), 1)), w.from().minusNanos(1_000), OrderStatus.PAID);
        // 같은 주문의 다른 결제 거절 기록은 주문을 두 번 세지 않고, 거절 기록만 있는 주문은 빠진다
        rejectedRecord(shipped, krw(23_000), w.from().plusSeconds(1), OrderPayment.Result.REJECTED_ALREADY_PAID);
        long rejectedOnly = placedOrder(quote(KRW, DOMESTIC, line(105, 7105, "상품105", krw(90_000), 1)));
        rejectedRecord(rejectedOnly, krw(93_000), w.from().plusSeconds(2), OrderPayment.Result.REJECTED_PAYMENT_MISMATCH);

        OrderSalesSummaryInfo info = summarize(w);

        assertThat(info.from()).isEqualTo(w.from());
        assertThat(info.to()).isEqualTo(w.to());
        assertThat(info.definitionVersion()).isEqualTo("v1");
        assertThat(info.groups()).hasSize(1);
        OrderSalesSummaryInfo.Group group = info.groups().getFirst();
        assertThat(group.shippingScope()).isEqualTo(DOMESTIC);
        assertThat(group.paidOrderCount()).isEqualTo(2);
        assertThat(group.itemsAmount()).isEqualTo(krw(25_000));
        assertThat(group.shippingFeeAmount()).isEqualTo(krw(6_000));
        assertThat(group.grossAmount()).isEqualTo(krw(31_000));
        assertThat(group.refundedAmount()).isEqualTo(krw(0));
        assertThat(group.netAmount()).isEqualTo(krw(31_000));
        assertThat(group.cancellationOrderCount()).isZero();
        assertThat(group.returnOrderCount()).isZero();
        assertThat(info.products()).extracting(OrderSalesSummaryInfo.Product::productId).containsExactly(7101L, 7102L);
        assertThat(info.productsTruncated()).isFalse();
    }

    @Test
    void activeMonthApprovalCutoffRereadsRecordedRefunds() {
        ZoneId seoul = ZoneId.of("Asia/Seoul");
        Instant monthStart = window().from().atZone(seoul).toLocalDate().withDayOfMonth(1).atStartOfDay(seoul).toInstant();
        Instant cutoff = monthStart.plus(Duration.ofDays(10));
        Window activeMonth = new Window(monthStart, cutoff);

        paidOrder(quote(KRW, DOMESTIC, line(601, 7601, "상품601", krw(8_000), 1)), monthStart.minusNanos(1_000), OrderStatus.PAID);
        long refundedOrder = paidOrder(quote(KRW, DOMESTIC, line(602, 7602, "상품602", krw(10_000), 2)), monthStart, OrderStatus.CANCEL_REQUESTED);
        paidOrder(quote(USD, INTERNATIONAL, line(603, 7603, "Product603", usd(4_250), 1)), cutoff, OrderStatus.PAID);

        OrderSalesSummaryInfo beforeRefund = summarize(activeMonth);

        assertThat(beforeRefund.from()).isEqualTo(monthStart);
        assertThat(beforeRefund.to()).isEqualTo(cutoff);
        assertThat(beforeRefund.groups()).singleElement().satisfies(group -> {
            assertThat(group.shippingScope()).isEqualTo(DOMESTIC);
            assertThat(group.paidOrderCount()).isEqualTo(1);
            assertThat(group.grossAmount()).isEqualTo(krw(23_000));
            assertThat(group.refundedAmount()).isEqualTo(krw(0));
            assertThat(group.netAmount()).isEqualTo(krw(23_000));
        });

        // 상한(to)은 결제 승인 코호트에만 적용한다. 환불은 각 조회 시점에 커밋된 기록을 읽는다.
        tx().executeWithoutResult(s -> claim(refundedOrder, Claim.Type.CANCELLATION, Claim.Status.REFUNDED, 23_000L, KRW, cutoff.plusSeconds(1)));
        OrderSalesSummaryInfo afterRefund = summarize(activeMonth);

        assertThat(afterRefund.from()).isEqualTo(monthStart);
        assertThat(afterRefund.to()).isEqualTo(cutoff);
        assertThat(afterRefund.groups()).singleElement().satisfies(group -> {
            assertThat(group.shippingScope()).isEqualTo(DOMESTIC);
            assertThat(group.paidOrderCount()).isEqualTo(1);
            assertThat(group.grossAmount()).isEqualTo(krw(23_000));
            assertThat(group.refundedAmount()).isEqualTo(krw(23_000));
            assertThat(group.netAmount()).isEqualTo(krw(0));
        });

        List<OrderSalesSummaryInfo.Group> extendedGroups = summarize(new Window(monthStart, cutoff.plusNanos(1_000))).groups();

        assertThat(extendedGroups).hasSize(2);
        assertThat(extendedGroups.getFirst()).isEqualTo(afterRefund.groups().getFirst());
        OrderSalesSummaryInfo.Group usdGroup = extendedGroups.getLast();
        assertThat(usdGroup.shippingScope()).isEqualTo(INTERNATIONAL);
        assertThat(usdGroup.paidOrderCount()).isEqualTo(1);
        assertThat(usdGroup.grossAmount()).isEqualTo(usd(29_250));
        assertThat(usdGroup.refundedAmount()).isEqualTo(usd(0));
        assertThat(usdGroup.netAmount()).isEqualTo(usd(29_250));
    }

    @Test
    void currenciesAndShippingScopesAreSeparateGroupsInCodeOrderWithoutConversion() {
        Window w = window();
        paidOrder(quote(USD, INTERNATIONAL, line(201, 7201, "Product201", usd(4_000), 1)), w.from(), OrderStatus.PAID);
        paidOrder(quote(KRW, INTERNATIONAL, line(202, 7202, "상품202", krw(30_000), 1)), w.from(), OrderStatus.DELIVERED);
        paidOrder(quote(USD, DOMESTIC, line(203, 7203, "Product203", usd(2_000), 2)), w.from(), OrderStatus.PREPARING);
        // 결제 뒤 취소 · 반품 완료로 넘어간 주문도 그날 결제 매출이다(환불은 refundedAmount 로 따로 뺀다)
        paidOrder(quote(KRW, DOMESTIC, line(204, 7204, "상품204", krw(10_000), 1)), w.from(), OrderStatus.CANCELED);
        paidOrder(quote(KRW, DOMESTIC, line(205, 7205, "상품205", krw(20_000), 1)), w.from(), OrderStatus.RETURNED);

        List<OrderSalesSummaryInfo.Group> groups = summarize(w).groups();

        assertThat(groups).extracting(group -> group.grossAmount().currency() + "/" + group.shippingScope())
            .containsExactly("KRW/DOMESTIC", "KRW/INTERNATIONAL", "USD/DOMESTIC", "USD/INTERNATIONAL");
        assertThat(groups).extracting(OrderSalesSummaryInfo.Group::paidOrderCount).containsExactly(2L, 1L, 1L, 1L);
        assertThat(groups).extracting(OrderSalesSummaryInfo.Group::itemsAmount).containsExactly(krw(30_000), krw(30_000), usd(4_000), usd(4_000));
        assertThat(groups).extracting(OrderSalesSummaryInfo.Group::shippingFeeAmount).containsExactly(krw(6_000), krw(25_000), usd(3_000), usd(25_000));
        assertThat(groups).extracting(OrderSalesSummaryInfo.Group::grossAmount).containsExactly(krw(36_000), krw(55_000), usd(7_000), usd(29_000));
        assertThat(groups).extracting(OrderSalesSummaryInfo.Group::netAmount).containsExactly(krw(36_000), krw(55_000), usd(7_000), usd(29_000));
    }

    @Test
    void refundsCountOnlyRecordedStatusesAndClaimOrderCountsAreDistinctPerOrder() {
        Window w = window();
        // A 23,000: 취소 둘(환불 완료 1,000 · 완료 2,000) — 환불 3,000, 취소 주문 1
        long a = paidOrder(quote(KRW, DOMESTIC, line(301, 7301, "상품301", krw(10_000), 2)), w.from(), OrderStatus.CANCEL_REQUESTED);
        claim(a, Claim.Type.CANCELLATION, Claim.Status.REFUNDED, 1_000L, KRW);
        claim(a, Claim.Type.CANCELLATION, Claim.Status.COMPLETED, 2_000L, KRW);
        // B 13,000: 반품 셋(복원 실패 4,000 은 환불 기록, 접수 · 승인(환불 대기)은 0) — 반품 주문 1
        long b = paidOrder(quote(KRW, DOMESTIC, line(302, 7302, "상품302", krw(10_000), 1)), w.from(), OrderStatus.RETURN_REQUESTED);
        claim(b, Claim.Type.RETURN, Claim.Status.RESTORATION_FAILED, 4_000L, KRW);
        claim(b, Claim.Type.RETURN, Claim.Status.REQUESTED, null, null);
        claim(b, Claim.Type.RETURN, Claim.Status.APPROVED, 500L, KRW);
        // C 13,000: 취소 접수 · 환불 실패는 환불 0 이지만 취소 주문 1, 거절된 반품은 반품 주문이 아니다
        long c = paidOrder(quote(KRW, DOMESTIC, line(303, 7303, "상품303", krw(10_000), 1)), w.from(), OrderStatus.PAID);
        claim(c, Claim.Type.CANCELLATION, Claim.Status.REQUESTED, 5_000L, KRW);
        claim(c, Claim.Type.CANCELLATION, Claim.Status.REFUND_FAILED, 6_000L, KRW);
        claim(c, Claim.Type.RETURN, Claim.Status.REJECTED, 7_000L, KRW);
        // D 13,000: 거절된 취소만 — 어디에도 세지 않는다
        long d = paidOrder(quote(KRW, DOMESTIC, line(304, 7304, "상품304", krw(10_000), 1)), w.from(), OrderStatus.PAID);
        claim(d, Claim.Type.CANCELLATION, Claim.Status.REJECTED, 8_000L, KRW);
        // E 13,000: 반품 완료 3,000 — 환불 기록, 반품 주문 1
        long e = paidOrder(quote(KRW, DOMESTIC, line(305, 7305, "상품305", krw(10_000), 1)), w.from(), OrderStatus.RETURNED);
        claim(e, Claim.Type.RETURN, Claim.Status.COMPLETED, 3_000L, KRW);
        // 구간 밖 주문의 환불은 섞이지 않는다
        long outside = paidOrder(quote(KRW, DOMESTIC, line(306, 7306, "상품306", krw(10_000), 1)), w.from().minusSeconds(1), OrderStatus.CANCELED);
        claim(outside, Claim.Type.CANCELLATION, Claim.Status.REFUNDED, 9_000L, KRW);

        OrderSalesSummaryInfo info = summarize(w);

        assertThat(info.groups()).hasSize(1);
        OrderSalesSummaryInfo.Group group = info.groups().getFirst();
        assertThat(group.paidOrderCount()).isEqualTo(5);
        assertThat(group.grossAmount()).isEqualTo(krw(75_000));
        assertThat(group.refundedAmount()).isEqualTo(krw(10_000));
        assertThat(group.netAmount()).isEqualTo(krw(65_000));
        assertThat(group.cancellationOrderCount()).as("A · C — 한 주문의 취소 둘은 하나로 센다").isEqualTo(2);
        assertThat(group.returnOrderCount()).as("B · E — C 의 거절된 반품은 빠진다").isEqualTo(2);
    }

    @Test
    void refundCurrencyDifferentFromOrderCurrencyFailsWholeSummaryWithoutPartialGroups() {
        Window w = window();
        long order = paidOrder(quote(KRW, DOMESTIC, line(401, 7401, "상품401", krw(10_000), 1)), w.from(), OrderStatus.CANCEL_REQUESTED);
        claim(order, Claim.Type.CANCELLATION, Claim.Status.REFUNDED, 1_000L, USD);

        assertThatThrownBy(() -> summarize(w)).isInstanceOfSatisfying(OrderException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.SALES_SUMMARY_INCONSISTENT));
    }

    @Test
    void productsAggregateByProductAndCurrencyWithLatestNameAndStableOrder() {
        Window w = window();
        paidOrder(quote(KRW, DOMESTIC, line(501, 7501, "상품501", krw(10_000), 2), line(502, 7502, "상품502", krw(5_000), 1)), w.from(), OrderStatus.PAID);
        // 같은 상품의 다른 SKU 가 바뀐 이름으로 — 더 최근 주문 항목의 이름이 이긴다
        paidOrder(quote(KRW, DOMESTIC, line(503, 7501, "상품501 새 이름", krw(10_000), 1), line(502, 7502, "상품502", krw(5_000), 3)),
            w.from().plusSeconds(1), OrderStatus.SHIPPING);
        paidOrder(quote(KRW, DOMESTIC, line(504, 7504, "상품504", krw(20_000), 1)), w.from().plusSeconds(2), OrderStatus.PAID);
        // 같은 상품이라도 통화가 다르면 다른 행이다
        paidOrder(quote(USD, DOMESTIC, line(505, 7501, "Product501", usd(1_500), 1)), w.from().plusSeconds(3), OrderStatus.PAID);
        // 구간 밖
        paidOrder(quote(KRW, DOMESTIC, line(506, 7506, "상품506", krw(99_000), 1)), w.to(), OrderStatus.PAID);

        List<OrderSalesSummaryInfo.Product> products = summarize(w).products();

        // 줄 금액 내림차순, 같은 금액(20,000)은 상품 아이디 오름차순
        assertThat(products).extracting(OrderSalesSummaryInfo.Product::productId).containsExactly(7501L, 7502L, 7504L, 7501L);
        assertThat(products).extracting(OrderSalesSummaryInfo.Product::lineAmount).containsExactly(krw(30_000), krw(20_000), krw(20_000), usd(1_500));
        assertThat(products).extracting(OrderSalesSummaryInfo.Product::quantity).containsExactly(3L, 4L, 1L, 1L);
        assertThat(products).extracting(OrderSalesSummaryInfo.Product::orderCount).containsExactly(2L, 2L, 1L, 1L);
        assertThat(products).extracting(OrderSalesSummaryInfo.Product::productName).containsExactly("상품501 새 이름", "상품502", "상품504", "Product501");

        // 상한은 통화별 질의의 limit 이다 — 그 통화 정렬의 앞 행만 돌려준다(1,000행 상한 · 잘림 표시는 Processor 가 limit + 1 로 판정, FacadeTest)
        assertThat(port.findProducts(w.from(), w.to(), CurrencyCode.KRW, 2)).extracting(OrderSalesProductQueryResult::productId).containsExactly(7501L, 7502L);
        assertThat(port.findProducts(w.from(), w.to(), CurrencyCode.USD, 2)).extracting(OrderSalesProductQueryResult::productId).containsExactly(7501L);
    }

    @Test
    void emptyWindowIsEmptyLists() {
        OrderSalesSummaryInfo info = summarize(window());

        assertThat(info.groups()).isEmpty();
        assertThat(info.products()).isEmpty();
        assertThat(info.productsTruncated()).isFalse();
    }
}
