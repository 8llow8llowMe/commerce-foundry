package com.commercefoundry.domainlayer.order.support;

import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.COMPLETED;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.REFUNDED;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.REFUND_FAILED;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.REJECTED;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.REQUESTED;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.RESTORATION_FAILED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.commercefoundry.domainlayer.order.application.command.RepeatedCancellationMemberQuery;
import com.commercefoundry.domainlayer.order.application.info.RepeatedCancellationMemberInfo;
import com.commercefoundry.domainlayer.order.application.info.RepeatedCancellationMemberInfo.Member;
import com.commercefoundry.domainlayer.order.application.port.in.RepeatedCancellationMemberUseCase;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * H2 · PostgreSQL 에서 같게 확인하는 반복 취소 회원 집계 계약 (#224) — 실제 Processor(읽기 전용 새 트랜잭션) · QueryDSL 엔티티 조인 집계 · DB 다.
 * 결제 후 취소 클레임만 상태와 무관하게 세고, 회원별 서로 다른 주문 수 · 창 경계 · 하한 · keyset · 잘림을 본다. 값은 모두 가짜다.
 */
public abstract class RepeatedCancellationMemberQueryContract {

    protected static final Instant NOW = Instant.parse("2026-12-01T00:00:00.123456Z");
    protected static final Instant FROM = Instant.parse("2026-11-01T00:00:00.123456Z");
    protected static final Instant CUTOFF = Instant.parse("2026-11-30T00:00:00.123456Z");
    private static final Instant LAST_MICROSECOND = CUTOFF.minus(1, ChronoUnit.MICROS);

    private final AtomicLong ids = new AtomicLong(10_000);

    @Autowired protected RepeatedCancellationMemberUseCase useCase;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired private EntityManagerFactory entityManagerFactory;

    @BeforeEach
    void clearFixtures() {
        jdbc.update("delete from orders.claim");
        jdbc.update("delete from orders.orders");
    }

    @Test
    void countsDistinctCanceledOrdersPerMemberOfEveryStatusAndIgnoresReturns() {
        long partial = order(101);
        cancellation(partial, COMPLETED, FROM);
        cancellation(partial, REJECTED, FROM.plusSeconds(3_600));
        cancellation(order(101), REFUND_FAILED, FROM.plusSeconds(7_200));
        long twicePartial = order(102);
        cancellation(twicePartial, COMPLETED, FROM.plusSeconds(3_600));
        cancellation(twicePartial, COMPLETED, FROM.plusSeconds(10_800));
        returnRequest(order(102), FROM.plusSeconds(600));
        returnRequest(order(102), FROM.plusSeconds(900));
        cancellation(order(103), REQUESTED, FROM.plusSeconds(60));
        cancellation(order(103), REFUNDED, FROM.plusSeconds(120));
        cancellation(order(103), RESTORATION_FAILED, LAST_MICROSECOND);
        Statistics statistics = resetStatistics();

        var atLeastTwo = read(2, 0, 50);

        assertThat(atLeastTwo.members()).containsExactly(
            new Member(101, 2, FROM.plusSeconds(7_200)),
            new Member(103, 3, LAST_MICROSECOND));
        assertThat(atLeastTwo.truncated()).isFalse();
        assertThat(statistics.getPrepareStatementCount()).as("집계 한 문장").isOne();
        assertThat(statistics.getEntityLoadCount()).as("엔티티를 올리지 않는 투영").isZero();

        assertThat(read(3, 0, 50).members()).containsExactly(new Member(103, 3, LAST_MICROSECOND));
        assertThat(read(4, 0, 50).members()).isEmpty();
    }

    @Test
    void aRejectedRequestAloneMakesAnOrderCountAndCanBeTheLatestRequest() {
        cancellation(order(401), COMPLETED, FROM.plusSeconds(60));
        cancellation(order(401), REJECTED, FROM.plusSeconds(120));
        cancellation(order(402), COMPLETED, FROM.plusSeconds(60));

        // 상태를 거르지 않는다 — 거절된 요청만 있는 주문도 한 주문으로 세고, 가장 늦은 접수 시각이 될 수 있다.
        assertThat(read(2, 0, 50).members()).containsExactly(new Member(401, 2, FROM.plusSeconds(120)));
    }

    @Test
    void countsOnlyClaimsRequestedFromInclusiveToCutoffExclusive() {
        cancellation(order(201), COMPLETED, FROM);
        cancellation(order(201), COMPLETED, LAST_MICROSECOND);
        cancellation(order(201), COMPLETED, FROM.minus(1, ChronoUnit.MICROS));
        cancellation(order(201), COMPLETED, CUTOFF);
        long straddling = order(202);
        cancellation(straddling, COMPLETED, FROM.minus(1, ChronoUnit.MICROS));
        cancellation(straddling, COMPLETED, FROM.plusSeconds(1));
        cancellation(order(202), COMPLETED, CUTOFF);

        assertThat(read(2, 0, 50).members()).containsExactly(new Member(201, 2, LAST_MICROSECOND));
        assertThat(read(3, 0, 50).members()).isEmpty();
    }

    @Test
    void pagesMembersByAscendingIdAfterTheCursorAndReportsTruncation() {
        for (long member : new long[] {305, 301, 304, 302, 303}) {
            cancellation(order(member), COMPLETED, FROM.plusSeconds(member));
            cancellation(order(member), COMPLETED, FROM.plusSeconds(member + 1));
        }
        cancellation(order(300), COMPLETED, FROM);
        cancellation(order(306), COMPLETED, FROM);

        // 기준 미달 회원(300 · 306)은 HAVING 이 LIMIT 앞에서 걸러 쪽 크기 · 잘림 판정에 끼지 않는다.
        assertPage(read(2, 304, 1), false, 305);
        assertPage(read(2, 0, 2), true, 301, 302);
        assertPage(read(2, 302, 2), true, 303, 304);
        assertPage(read(2, 304, 2), false, 305);
        assertPage(read(2, 302, 3), false, 303, 304, 305);
        assertPage(read(2, 305, 50), false);
        assertPage(read(2, Long.MAX_VALUE, 1), false);
        assertThat(read(2, 0, 1).members()).containsExactly(new Member(301, 2, FROM.plusSeconds(302)));
    }

    @Test
    void rejectsFutureCutoffBeforeReadingAndReturnsAnExplicitEmptyWindow() {
        Statistics statistics = resetStatistics();

        assertThatIllegalArgumentException().isThrownBy(() -> useCase.read(
            new RepeatedCancellationMemberQuery(FROM, NOW.plus(1, ChronoUnit.MICROS), 2, 0, 10)));
        assertThat(statistics.getPrepareStatementCount()).isZero();

        var empty = useCase.read(new RepeatedCancellationMemberQuery(NOW.minus(Duration.ofDays(31)), NOW, 2, 0, 1));
        assertThat(empty.members()).isEmpty();
        assertThat(empty.truncated()).isFalse();
    }

    private RepeatedCancellationMemberInfo read(int minOrders, long afterMemberId, int limit) {
        return useCase.read(new RepeatedCancellationMemberQuery(FROM, CUTOFF, minOrders, afterMemberId, limit));
    }

    private static void assertPage(RepeatedCancellationMemberInfo page, boolean truncated, long... memberIds) {
        assertThat(page.members()).extracting(Member::memberId).containsExactly(Arrays.stream(memberIds).boxed().toArray(Long[]::new));
        assertThat(page.truncated()).isEqualTo(truncated);
    }

    private Statistics resetStatistics() {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        return statistics;
    }

    /** 결제 완료 뒤 상태의 국내 KRW 주문 한 건. 금액 · 배송 값은 check 제약을 지키는 최소값이다. */
    protected long order(long memberId) {
        long id = ids.incrementAndGet();
        OffsetDateTime at = timestamp(FROM.minus(Duration.ofDays(1)));
        jdbc.update("""
            insert into orders.orders (id, created_at, updated_at, items_amount, items_currency, member_id, payment_due_at,
                shipping_base_fee_amount, shipping_base_fee_currency, shipping_fee_amount, shipping_fee_currency,
                shipping_free_shipping_applied, shipping_policy_version, shipping_remote_area_surcharge_amount,
                shipping_remote_area_surcharge_currency, shipping_scope, status, stock_reservation_id, total_amount, total_currency, version)
            values (?, ?, ?, 1000, 'KRW', ?, ?, 0, 'KRW', 0, 'KRW', false, 1, 0, 'KRW', 'DOMESTIC', 'CANCELED', ?, 1000, 'KRW', 0)
            """, id, at, at, memberId, at, id);
        return id;
    }

    /** 결제 후 취소 클레임 — 상태별 check 제약(다음 시각 · 실패 코드 · 거절 결정)에 맞춘다. */
    protected void cancellation(long orderId, Claim.Status status, Instant requestedAt) {
        boolean scheduled = status == REQUESTED || status == REFUNDED;
        boolean failed = status == REFUND_FAILED || status == RESTORATION_FAILED;
        boolean rejected = status == REJECTED;
        jdbc.update("""
            insert into orders.claim (id, order_id, request_key, type, status, created_at, updated_at, attempt_count, next_attempt_at, failure_code,
                payment_id, expected_refund_amount, expected_refund_currency, decision_reason, decided_by_member_id, decided_at, version)
            values (?, ?, ?, 'CANCELLATION', ?, ?, ?, 0, ?, ?, 200, 1000, 'KRW', ?, ?, ?, 0)
            """, ids.incrementAndGet(), orderId, UUID.randomUUID(), status.name(), timestamp(requestedAt), timestamp(NOW),
            scheduled ? timestamp(NOW) : null, failed ? "TEST_FAILURE" : null,
            rejected ? "test rejection" : null, rejected ? 100L : null, rejected ? timestamp(NOW) : null);
    }

    /** 접수만 된 반품 — 회원 집계에 들어가면 안 된다. */
    protected void returnRequest(long orderId, Instant requestedAt) {
        jdbc.update("""
            insert into orders.claim (id, order_id, request_key, type, status, created_at, updated_at, attempt_count, version)
            values (?, ?, ?, 'RETURN', 'REQUESTED', ?, ?, 0, 0)
            """, ids.incrementAndGet(), orderId, UUID.randomUUID(), timestamp(requestedAt), timestamp(NOW));
    }

    protected static OffsetDateTime timestamp(Instant at) {
        return at == null ? null : at.atOffset(ZoneOffset.UTC);
    }

    @TestConfiguration(proxyBeanMethods = false)
    public static class FixedClock {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
