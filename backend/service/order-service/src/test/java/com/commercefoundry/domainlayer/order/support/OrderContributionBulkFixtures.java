package com.commercefoundry.domainlayer.order.support;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.jdbc.core.JdbcTemplate;

/** 상한 규모의 합성 PAID 주문을 테이블마다 한 문장으로 넣는다. 주문 번호 {@code n}은 1부터이며 식별자는 {@code base}에서 만든다. */
public final class OrderContributionBulkFixtures {

    /** 한 번에 만드는 주문은 99,999건까지, 라인은 99개까지다. */
    private static final long BLOCK = 10_000_000L;
    private static final AtomicLong BLOCKS = new AtomicLong(8_000_000_000_000_000L);

    private OrderContributionBulkFixtures() {
    }

    public static long paidOrders(JdbcTemplate jdbc, int count, int lines, Instant approvedAt) {
        long base = orders(jdbc, count, lines, approvedAt);
        paidApprovals(jdbc, base, 1, count, lines, approvedAt);
        return base;
    }

    /** 라인마다 100원 2개인 배송비 없는 주문. 결제 판정은 {@link #paidApprovals}로 따로 넣는다. */
    public static long orders(JdbcTemplate jdbc, int count, int lines, Instant approvedAt) {
        long base = BLOCKS.getAndAdd(BLOCK);
        var at = Timestamp.from(approvedAt);
        jdbc.update("""
            insert into orders.orders (id, created_at, updated_at, items_amount, items_currency, member_id, payment_due_at, shipping_base_fee_amount,
                shipping_base_fee_currency, shipping_fee_amount, shipping_fee_currency, shipping_free_shipping_applied, shipping_policy_version,
                shipping_remote_area_surcharge_amount, shipping_remote_area_surcharge_currency, shipping_scope, status, stock_reservation_id,
                total_amount, total_currency, version)
            select ? + n, ?, ?, 200 * ?, 'KRW', 7, ?, 0, 'KRW', 0, 'KRW', false, 1, 0, 'KRW', 'DOMESTIC', 'PAID', ? + n, 200 * ?, 'KRW', 0
            from generate_series(1, ?) n
            """, base, at, at, lines, at, base, lines, count);
        jdbc.update("""
            insert into orders.order_item (id, created_at, updated_at, custom_option_hash, custom_order, line_amount, line_currency, line_no,
                option_name, order_id, product_id, product_name, quantity, sku_id, unit_price_amount, unit_price_currency)
            select ? + n * 100 + line, ?, ?, '', false, 200, 'KRW', line, '기본', ? + n, 101, '합성 상품', 2, 201, 100, 'KRW'
            from generate_series(1, ?) n, generate_series(1, ?) line
            """, base, at, at, base, count, lines);
        return base;
    }

    /** 승인 시각이 모두 같아 주문 번호 순으로 조회된다. */
    public static void paidApprovals(JdbcTemplate jdbc, long base, int firstOrder, int lastOrder, int lines, Instant approvedAt) {
        var at = Timestamp.from(approvedAt);
        jdbc.update("""
            insert into orders.order_payment (id, created_at, updated_at, approved_at, event_id, member_id, order_id, paid_order_id, payment_id, result,
                stock_reservation_id, total_amount, total_currency)
            select ? + n, ?, ?, ?, gen_random_uuid(), 7, ? + n, ? + n, ? + n, 'PAID', ? + n, 200 * ?, 'KRW'
            from generate_series(?, ?) n
            """, base, at, at, at, base, base, paymentId(base, 0), base, lines, firstOrder, lastOrder);
    }

    /** 주문마다 첫 라인 1개를 취소하고 100원을 환불한 기록. */
    public static void recordedCancellations(JdbcTemplate jdbc, long base, int firstOrder, int lastOrder) {
        jdbc.update("""
            insert into orders.claim (id, created_at, updated_at, order_id, request_key, type, status, expected_refund_amount, expected_refund_currency,
                payment_id, attempt_count, next_attempt_at, version)
            select ? + n, now(), now(), ? + n, gen_random_uuid(), 'CANCELLATION', 'REFUNDED', 100, 'KRW', ? + n, 0, now(), 0
            from generate_series(?, ?) n
            """, base, base, paymentId(base, 0), firstOrder, lastOrder);
        jdbc.update("""
            insert into orders.claim_item (id, created_at, updated_at, claim_id, order_item_id, quantity, reason)
            select ? + n, now(), now(), ? + n, ? + n * 100 + 1, 1, 'OTHER' from generate_series(?, ?) n
            """, base, base, base, firstOrder, lastOrder);
    }

    public static long orderId(long base, int order) {
        return base + order;
    }

    public static long paymentId(long base, int order) {
        return base + 1_000_000 + order;
    }
}
