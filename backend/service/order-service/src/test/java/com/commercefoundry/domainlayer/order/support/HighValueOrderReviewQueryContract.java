package com.commercefoundry.domainlayer.order.support;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.commercefoundry.domainlayer.order.application.command.HighValueOrderReviewQuery;
import com.commercefoundry.domainlayer.order.application.info.HighValueOrderReviewInfo;
import com.commercefoundry.domainlayer.order.application.info.HighValueOrderReviewInfo.Candidate;
import com.commercefoundry.domainlayer.order.application.port.in.HighValueOrderReviewUseCase;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.shared.commerce.CurrencyCode;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * H2 · PostgreSQL 에서 같게 확인하는 고액 주문 검토 후보 계약 (#224) — 실제 Processor(읽기 전용 새 트랜잭션) · QueryDSL · DB 다.
 * 통화별 하한 경계, 출고 전 상태, 주문 생성 시각 창, keyset · 잘림을 본다. 값은 모두 가짜다.
 */
public abstract class HighValueOrderReviewQueryContract {

    protected static final Instant NOW = Instant.parse("2026-12-01T00:00:00.123456Z");
    protected static final Instant FROM = Instant.parse("2026-11-01T00:00:00.123456Z");
    protected static final Instant CUTOFF = Instant.parse("2026-11-30T00:00:00.123456Z");
    protected static final long MIN_KRW = 1_000_000;
    protected static final long MIN_USD = 100_000;
    private static final Instant LAST_MICROSECOND = CUTOFF.minus(1, ChronoUnit.MICROS);
    private static final long SHIPPING_FEE = 500;

    @Autowired protected HighValueOrderReviewUseCase useCase;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired private EntityManagerFactory entityManagerFactory;

    @BeforeEach
    void clearFixtures() {
        jdbc.update("delete from orders.orders");
    }

    @Test
    void comparesTheTotalIncludingShippingWithTheMinimumOfItsOwnCurrency() {
        order(101, KRW, MIN_KRW - 1);
        order(102, KRW, MIN_KRW);
        order(103, KRW, MIN_USD);
        order(104, USD, MIN_USD - 1);
        order(105, USD, MIN_USD);
        order(106, USD, MIN_KRW);
        Statistics statistics = resetStatistics();

        // 103 은 USD 하한(100,000)과 같은 숫자의 KRW 금액이다 — 다른 통화의 하한에 걸리지 않는다. 픽스처의 총액에는 배송비 500 이 들어 있다.
        assertPage(read(0, 50), false, 102, 105, 106);
        assertThat(statistics.getPrepareStatementCount()).as("조회 한 문장").isOne();
        assertThat(statistics.getEntityLoadCount()).as("엔티티를 올리지 않는 투영").isZero();

        // 하한의 대소가 거꾸로여도 통화를 섞지 않는다.
        assertPage(useCase.read(new HighValueOrderReviewQuery(FROM, CUTOFF, MIN_USD, MIN_KRW, 0, 50)), false, 101, 102, 103, 106);
    }

    @Test
    void readsOnlyPaidOrdersNotYetShipped() {
        long id = 200;
        for (OrderStatus status : OrderStatus.values()) {
            order(id + status.ordinal(), status, FROM, KRW, MIN_KRW);
        }

        assertPage(read(0, 50), false,
            id + OrderStatus.PAID.ordinal(), id + OrderStatus.MAKING.ordinal(), id + OrderStatus.PREPARING.ordinal());
    }

    @Test
    void readsOrdersCreatedFromInclusiveToCutoffExclusive() {
        order(301, OrderStatus.PAID, FROM.minus(1, ChronoUnit.MICROS), KRW, MIN_KRW);
        order(302, OrderStatus.PAID, FROM, KRW, MIN_KRW);
        order(303, OrderStatus.PAID, LAST_MICROSECOND, KRW, MIN_KRW);
        order(304, OrderStatus.PAID, CUTOFF, KRW, MIN_KRW);

        assertThat(read(0, 50).candidates()).containsExactly(new Candidate(302, FROM), new Candidate(303, LAST_MICROSECOND));
    }

    @Test
    void pagesOrdersByAscendingIdAfterTheCursorAndReportsTruncation() {
        for (long id : new long[] {405, 401, 404, 402, 403}) {
            // 아이디와 반대로 가는 생성 시각 — 순서는 시각이 아니라 아이디다.
            order(id, OrderStatus.PAID, FROM.plusSeconds(1_000 - id), KRW, MIN_KRW);
        }
        order(400, KRW, MIN_KRW - 1);
        order(406, KRW, MIN_KRW - 1);

        // 하한 미달 주문(400 · 406)은 쪽 크기 · 잘림 판정에 끼지 않는다.
        assertPage(read(0, 2), true, 401, 402);
        assertPage(read(402, 2), true, 403, 404);
        assertPage(read(404, 2), false, 405);
        assertPage(read(404, 1), false, 405);
        assertPage(read(402, 3), false, 403, 404, 405);
        assertPage(read(405, 50), false);
        assertPage(read(Long.MAX_VALUE, 1), false);
    }

    @Test
    void rejectsFutureCutoffBeforeReadingAndReturnsAnExplicitEmptyWindow() {
        Statistics statistics = resetStatistics();

        assertThatIllegalArgumentException().isThrownBy(() -> useCase.read(
            new HighValueOrderReviewQuery(FROM, NOW.plus(1, ChronoUnit.MICROS), MIN_KRW, MIN_USD, 0, 10)));
        assertThat(statistics.getPrepareStatementCount()).isZero();

        assertPage(useCase.read(new HighValueOrderReviewQuery(NOW.minus(Duration.ofDays(31)), NOW, MIN_KRW, MIN_USD, 0, 1)), false);
    }

    private HighValueOrderReviewInfo read(long afterOrderId, int limit) {
        return useCase.read(new HighValueOrderReviewQuery(FROM, CUTOFF, MIN_KRW, MIN_USD, afterOrderId, limit));
    }

    private static void assertPage(HighValueOrderReviewInfo page, boolean truncated, long... orderIds) {
        assertThat(page.candidates()).extracting(Candidate::orderId).containsExactly(Arrays.stream(orderIds).boxed().toArray(Long[]::new));
        assertThat(page.truncated()).isEqualTo(truncated);
    }

    private Statistics resetStatistics() {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        return statistics;
    }

    protected void order(long id, CurrencyCode currency, long totalAmount) {
        order(id, OrderStatus.PAID, FROM, currency, totalAmount);
    }

    /** 결제 금액이 {@code totalAmount}(배송비 500 포함)인 주문 한 건. 나머지는 check 제약을 지키는 최소값이다. */
    protected void order(long id, OrderStatus status, Instant createdAt, CurrencyCode currency, long totalAmount) {
        OffsetDateTime at = createdAt.atOffset(ZoneOffset.UTC);
        String code = currency.name();
        jdbc.update("""
            insert into orders.orders (id, created_at, updated_at, items_amount, items_currency, member_id, payment_due_at,
                shipping_base_fee_amount, shipping_base_fee_currency, shipping_fee_amount, shipping_fee_currency,
                shipping_free_shipping_applied, shipping_policy_version, shipping_remote_area_surcharge_amount,
                shipping_remote_area_surcharge_currency, shipping_scope, status, stock_reservation_id, total_amount, total_currency, version)
            values (?, ?, ?, ?, ?, 100, ?, ?, ?, ?, ?, false, 1, 0, ?, 'DOMESTIC', ?, ?, ?, ?, 0)
            """, id, at, at, totalAmount - SHIPPING_FEE, code, at, SHIPPING_FEE, code, SHIPPING_FEE, code, code, status.name(), id, totalAmount, code);
    }

    @TestConfiguration(proxyBeanMethods = false)
    public static class FixedClock {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
