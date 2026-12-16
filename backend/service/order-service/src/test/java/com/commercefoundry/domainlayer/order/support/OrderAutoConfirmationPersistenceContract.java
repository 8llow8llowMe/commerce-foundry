package com.commercefoundry.domainlayer.order.support;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.OrderStatusHistoryRepository;
import com.commercefoundry.domainlayer.order.application.model.OrderConfirmationCandidate;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderAutoConfirmationProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusHistory;
import com.commercefoundry.domainlayer.order.domain.model.ReturnReapplyGrace;
import com.commercefoundry.domainlayer.order.domain.model.ReturnRefundPolicy.ReturnOutcome;
import com.commercefoundry.domainlayer.order.domain.model.StatusChangedBy;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;


/**
 * 자동 구매 확정의 실제 JPQL · 이력 원자성 · 반품/중복 경합 계약.
 *
 * <p>재접수 유예 기한(#722, {@code auto_confirm_due_at}) — 후보 조회 첫 배치 · 키셋 다음 배치 · 건별 확정 직전 검사가 같은 조건
 * ({@code 기한 is null or 기한 <= now})을 쓰고, 저장 · 읽기에서 값이 보존되는지 본다. 같은 DB 를 여러 시험이 나눠 쓰므로 유예 키셋 시험은 다른 시험보다
 * 늦은 배송 완료 구간({@code NOW + 30일})을 쓰고 그 구간 앞을 커서로 시작한다.
 */
public abstract class OrderAutoConfirmationPersistenceContract {
    protected static final Instant NOW = Instant.parse("2026-11-02T00:00:00Z");
    /** 건별 확정 시험의 실행 시각 — 기본 기간(7일)이 지나 {@code cutoff = NOW} 다. */
    private static final Instant RUN_AT = NOW.plus(Duration.ofDays(7));
    private static final ReturnReapplyGrace GRACE = autoConfirmation().reapplyGrace();
    private static final AtomicLong IDS = new AtomicLong(800000);
    @MockitoSpyBean protected OrderRepositoryPort orders;
    @Autowired protected OrderAutoConfirmationProcessor processor;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected PlatformTransactionManager transactionManager;
    @MockitoSpyBean protected OrderStatusHistoryRepository histories;

    private TransactionTemplate tx() { return new TransactionTemplate(transactionManager); }
    private long create(Instant delivered, OrderStatus status) {
        return create(delivered, status, null);
    }
    private long create(Instant delivered, OrderStatus status, Instant due) {
        long id = IDS.incrementAndGet();
        var order = Order.place(id, 7, domesticQuote(quoteLine(101, 1000, 1)), IDS::incrementAndGet, address("KR"), IDS.incrementAndGet(), NOW);
        tx().executeWithoutResult(s -> {
            orders.insert(order, OrderStatusHistory.created(IDS.incrementAndGet(), order));
            jdbc.update("update orders.orders set status = ?, delivered_at = ?, auto_confirm_due_at = ?, version = version + 1 where id = ?",
                status.name(), delivered == null ? null : Timestamp.from(delivered), due == null ? null : Timestamp.from(due), id);
        });
        return id;
    }
    private Order read(long id) { return tx().execute(s -> orders.findById(id).orElseThrow()); }
    private long historyCount(long id) {
        return jdbc.queryForObject("select count(*) from orders.order_status_history where order_id = ?", Long.class, id);
    }

    @Test
    void keysetFiltersStatusNullFutureAndIncludesExactBoundary() {
        Instant cutoff = NOW.minusSeconds(604800);
        long a = create(cutoff.minusSeconds(1), OrderStatus.DELIVERED);
        long b = create(cutoff, OrderStatus.DELIVERED);
        long c = create(cutoff, OrderStatus.DELIVERED);
        create(cutoff.plusNanos(1000), OrderStatus.DELIVERED);
        create(null, OrderStatus.DELIVERED);
        for (OrderStatus status : OrderStatus.values()) {
            if (status != OrderStatus.DELIVERED) { create(cutoff, status); }
        }
        var first = processor.findDue(NOW, cutoff, null, 2);
        assertThat(first).extracting(row -> row.orderId()).containsExactly(a, b);
        assertThat(processor.findDue(NOW, cutoff, first.getLast(), 2)).extracting(row -> row.orderId()).containsExactly(c);
    }

    @Test
    @DisplayName("재접수 유예 기한이 미래인 행은 첫 배치 · 키셋 다음 배치 모두에서 빠지고, 기한이 지났거나(정각 포함) 없는 행은 배송 완료 순서대로 든다 (#722)")
    void keysetAppliesReapplyDueOnFirstAndNextBatches() {
        Instant base = NOW.plus(Duration.ofDays(30));
        Instant now = base.plus(Duration.ofDays(30));
        Instant cutoff = now.minus(Duration.ofDays(7));
        long a = create(base, OrderStatus.DELIVERED);
        long futureByMicro = create(base.plusSeconds(1), OrderStatus.DELIVERED, now.plusNanos(1000));
        long exact = create(base.plusSeconds(1), OrderStatus.DELIVERED, now);
        long passed = create(base.plusSeconds(2), OrderStatus.DELIVERED, now.minusNanos(1000));
        long future = create(base.plusSeconds(2), OrderStatus.DELIVERED, now.plus(Duration.ofDays(1)));
        long noDue = create(base.plusSeconds(3), OrderStatus.DELIVERED);
        Set<Long> mine = Set.of(a, futureByMicro, exact, passed, future, noDue);

        // 첫 배치 — 다른 시험의 앞선 행이 섞여 있을 수 있어 이 시험의 행만 본다
        assertThat(processor.findDue(now, cutoff, null, 100)).extracting(OrderConfirmationCandidate::orderId).filteredOn(mine::contains)
            .containsExactly(a, exact, passed, noDue);
        // 키셋 다음 배치 — 이 구간 앞에서 시작해 두 건씩 넘긴다
        var first = processor.findDue(now, cutoff, new OrderConfirmationCandidate(0, base.minusSeconds(1)), 2);
        assertThat(first).extracting(OrderConfirmationCandidate::orderId).containsExactly(a, exact);
        var second = processor.findDue(now, cutoff, first.getLast(), 2);
        assertThat(second).extracting(OrderConfirmationCandidate::orderId).containsExactly(passed, noDue);
        assertThat(processor.findDue(now, cutoff, second.getLast(), 2)).isEmpty();
        // 기한이 미래인 행은 기한이 지나면 같은 질의에 든다
        assertThat(processor.findDue(now.plus(Duration.ofDays(1)), cutoff, new OrderConfirmationCandidate(0, base.minusSeconds(1)), 100))
            .extracting(OrderConfirmationCandidate::orderId).containsExactly(a, futureByMicro, exact, passed, future, noDue);
    }

    @Test
    @DisplayName("건별 확정 직전 검사도 같은 기한 조건이다 — 기한 직전이면 저장하지 않고, 정각이면 확정한다 (#722)")
    void processorRechecksReapplyDue() {
        long before = create(NOW, OrderStatus.DELIVERED, RUN_AT.plusNanos(1000));
        long exact = create(NOW, OrderStatus.DELIVERED, RUN_AT);

        assertThat(processor.confirm(before, RUN_AT, NOW)).isFalse();
        assertThat(read(before).status()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(historyCount(before)).isEqualTo(1);
        assertThat(processor.confirm(exact, RUN_AT, NOW)).isTrue();
        Order confirmed = read(exact);
        assertThat(confirmed.status()).isEqualTo(OrderStatus.PURCHASE_CONFIRMED);
        assertThat(confirmed.autoConfirmDueAt()).as("확정해도 기한 칸은 보존한다").isEqualTo(RUN_AT);
    }

    @Test
    @DisplayName("반품 정리로 배송 완료에 돌아온 주문의 기한이 헤더 저장(merge)으로 쓰이고 그대로 읽힌다 — 배송 완료 시각은 보존한다 (#722)")
    void reapplyDueRoundTripsThroughStatusChange() {
        long id = create(NOW, OrderStatus.RETURN_REQUESTED);
        Order requested = read(id);
        Instant settledAt = NOW.plus(Duration.ofDays(10)).plusNanos(123_456_789);
        Order settled = requested.settleReturn(ReturnOutcome.DELIVERED, settledAt, GRACE);

        tx().executeWithoutResult(s -> orders.saveStatusChange(settled,
            OrderStatusHistory.changedByService(IDS.incrementAndGet(), requested, settled, OrderStatusHistory.RETURN_REFUNDED)));

        Order stored = read(id);
        Instant due = NOW.plus(Duration.ofDays(17)).plusNanos(123_456_000);
        assertThat(settled.autoConfirmDueAt()).isEqualTo(due);
        assertThat(stored.autoConfirmDueAt()).isEqualTo(due);
        assertThat(stored.deliveredAt()).isEqualTo(requested.deliveredAt());
        assertThat(stored).usingRecursiveComparison().ignoringFields("version").isEqualTo(settled);
        assertThat(stored.version()).isEqualTo(requested.version() + 1);
        assertThat(processor.confirm(id, due.minusNanos(1000), due.minusNanos(1000).minus(Duration.ofDays(7)))).isFalse();
        assertThat(processor.confirm(id, due, due.minus(Duration.ofDays(7)))).isTrue();
    }

    @Test
    void confirmationIsIndependentAtomicAndIdempotent() {
        long id = create(NOW, OrderStatus.DELIVERED);
        Order before = read(id);
        tx().executeWithoutResult(outer -> {
            assertThat(processor.confirm(id, RUN_AT, NOW)).isTrue();
            outer.setRollbackOnly();
        });
        assertThat(processor.confirm(id, RUN_AT, NOW)).isFalse();
        Order after = read(id);
        assertThat(after.status()).isEqualTo(OrderStatus.PURCHASE_CONFIRMED);
        assertThat(after.deliveredAt()).isEqualTo(before.deliveredAt());
        assertThat(after.quote()).isEqualTo(before.quote());
        assertThat(after.shippingAddress()).isEqualTo(before.shippingAddress());
        assertThat(after.version()).isEqualTo(before.version() + 1);
        assertThat(historyCount(id)).isEqualTo(2);
        var row = jdbc.queryForMap("select changed_by_type, changed_by_id, reason from orders.order_status_history where order_id = ? and to_status = 'PURCHASE_CONFIRMED'", id);
        assertThat(row.get("changed_by_type")).isEqualTo("SYSTEM");
        assertThat(row.get("changed_by_id")).isNull();
        assertThat(row.get("reason")).isEqualTo("AUTO_PURCHASE_CONFIRMATION");
    }

    @Test
    void processorRechecksCandidateStateAndTimestamp() {
        assertThat(processor.confirm(create(null, OrderStatus.DELIVERED), RUN_AT, NOW)).isFalse();
        assertThat(processor.confirm(create(NOW.plusSeconds(1), OrderStatus.DELIVERED), RUN_AT, NOW)).isFalse();
        for (OrderStatus status : OrderStatus.values()) {
            if (status != OrderStatus.DELIVERED) {
                assertThat(processor.confirm(create(NOW, status), RUN_AT, NOW)).as(status.name()).isFalse();
            }
        }
        assertThat(processor.confirm(Long.MAX_VALUE, RUN_AT, NOW)).isFalse();
    }
    @Test
    @DisplayName("자동 확정가 읽은 직후 반품 요청가 커밋되면 자동 확정는 버전 충돌로 롤백된다")
    void concurrentReturnCommitFencesConfirmationAfterDeliveredRead() throws Exception {
        assertReturnCommitFencesConfirmation(null);
    }

    @Test
    @DisplayName("유예 기한이 지난 주문을 자동 확정가 읽은 직후 고객 재접수가 커밋되면 자동 확정는 버전 충돌로 롤백된다 (#722)")
    void reapplyAfterGraceFencesConfirmationAfterDeliveredRead() throws Exception {
        assertReturnCommitFencesConfirmation(RUN_AT);
    }

    @Test
    @DisplayName("포트 수준 @Version 방어 — 유예 기한이 지나 자동 확정이 먼저 커밋되면 그 전에 읽은 주문 값으로 만든 반품 요청 저장은 버전 충돌로 실패하고 확정 · 이력이 남는다"
        + " (#722). 고객 재접수 경로는 잠금 뒤 최신 상태를 읽어 전이 거절이다 — OrderReturnPersistenceContract")
    void confirmationCommitFencesStaleReapply() {
        long id = create(NOW, OrderStatus.DELIVERED, RUN_AT);
        Order readByReturn = read(id);

        assertThat(processor.confirm(id, RUN_AT, NOW)).isTrue();
        Order reapplied = readByReturn.changeStatus(OrderStatus.RETURN_REQUESTED);
        assertThatThrownBy(() -> tx().executeWithoutResult(s -> orders.saveStatusChange(reapplied, new OrderStatusHistory(IDS.incrementAndGet(), id,
            OrderStatus.DELIVERED, OrderStatus.RETURN_REQUESTED, StatusChangedBy.CUSTOMER, 7L, "CUSTOMER_RETURN_REQUESTED"))))
            .isInstanceOf(OptimisticLockingFailureException.class);

        assertThat(read(id).status()).isEqualTo(OrderStatus.PURCHASE_CONFIRMED);
        assertThat(historyCount(id)).isEqualTo(2);
    }

    private void assertReturnCommitFencesConfirmation(Instant due) throws Exception {
        long id = create(NOW, OrderStatus.DELIVERED, due);
        CountDownLatch loaded = new CountDownLatch(1);
        CountDownLatch returned = new CountDownLatch(1);
        OrderRepositoryPort target = AopTestUtils.getUltimateTargetObject(orders);
        doAnswer(call -> {
            Object result = call.callRealMethod();
            loaded.countDown();
            if (!returned.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Return writer did not complete");
            }
            return result;
        }).when(target).findById(id);
        var pool = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> confirmation = pool.submit(() -> {
                try {
                    return processor.confirm(id, RUN_AT, NOW);
                } catch (OptimisticLockingFailureException expected) {
                    return false;
                }
            });
            assertThat(loaded.await(5, TimeUnit.SECONDS)).isTrue();
            tx().executeWithoutResult(status -> assertThat(jdbc.update(
                "update orders.orders set status = 'RETURN_REQUESTED', version = version + 1 where id = ? and version = 1 and status = 'DELIVERED'", id)).isEqualTo(1));
            returned.countDown();
            assertThat(confirmation.get(10, TimeUnit.SECONDS)).isFalse();
        } finally {
            returned.countDown();
            pool.shutdownNow();
            reset(target);
        }
        assertThat(read(id).status()).isEqualTo(OrderStatus.RETURN_REQUESTED);
        assertThat(historyCount(id)).isEqualTo(1);
    }

    @Test
    @DisplayName("두 인스턴스가 같은 주문을 동시에 자동 확정하면 하나만 커밋해 확정 이력이 하나다")
    void twoConcurrentConfirmationsWriteOneHistory() throws Exception {
        long id = create(NOW, OrderStatus.DELIVERED);
        var pool = Executors.newFixedThreadPool(2);
        CountDownLatch bothRead = new CountDownLatch(2);
        OrderRepositoryPort target = AopTestUtils.getUltimateTargetObject(orders);
        doAnswer(call -> {
            Object result = call.callRealMethod();
            bothRead.countDown();
            if (!bothRead.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Competing reader did not arrive");
            }
            return result;
        }).when(target).findById(id);
        try {
            Callable<Boolean> action = () -> {
                try {
                    return processor.confirm(id, RUN_AT, NOW);
                } catch (OptimisticLockingFailureException ignored) {
                    return false;
                }
            };
            Future<Boolean> a = pool.submit(action);
            Future<Boolean> b = pool.submit(action);
            assertThat(List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        } finally {
            pool.shutdownNow();
            reset(target);
        }
        assertThat(historyCount(id)).isEqualTo(2);

    }

    @Test
    @DisplayName("이력 저장이 실패하면 이미 flush 한 상태도 롤백된다")
    void historyFailureRollsBackAlreadyFlushedState() {
        long id = create(NOW, OrderStatus.DELIVERED);
        OrderStatusHistoryRepository target = AopTestUtils.getUltimateTargetObject(histories);
        doThrow(new IllegalStateException("SimulatedHistoryFailure")).when(target).save(any());
        try {
            assertThatThrownBy(() -> processor.confirm(id, RUN_AT, NOW)).isInstanceOf(IllegalStateException.class);
            assertThat(read(id).status()).isEqualTo(OrderStatus.DELIVERED);
            assertThat(historyCount(id)).isEqualTo(1);

        } finally {
            reset(target);
        }
    }

}
