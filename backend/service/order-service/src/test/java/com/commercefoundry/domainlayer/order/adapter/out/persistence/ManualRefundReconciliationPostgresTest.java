package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@EnabledWithDockerOrOnCi
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=validate")
class ManualRefundReconciliationPostgresTest extends ManualRefundReconciliationPersistenceContract {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");

    @Test
    void competingPageCannotWriteWhileTheCursorIsLocked() throws Exception {
        processor.apply(processor.cursor(), finalPage(0), GRACE);
        var cursor = processor.cursor();
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var transaction = new TransactionTemplate(transactions);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var winner = executor.submit(() -> transaction.executeWithoutResult(status -> {
                processor.apply(cursor, finalPage(11, 11), GRACE);
                em.flush();
                locked.countDown();
                try {
                    assertThat(release.await(15, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(exception);
                }
            }));
            try {
                assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
                var loser = executor.submit(() -> processor.apply(cursor, finalPage(12, 12), GRACE));
                assertThatThrownBy(() -> loser.get(5, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(PessimisticLockingFailureException.class);
            } finally {
                release.countDown();
            }
            winner.get(5, TimeUnit.SECONDS);
        }

        assertThat(observations.findById(11L)).isPresent();
        assertThat(observations.findById(12L)).isEmpty();
        assertThat(processor.cursor().generation()).isEqualTo(cursor.generation() + 1);
    }

    @Test
    void concurrentFirstPagesKeepOnlyTheWinningCursorAndObservations() throws Exception {
        var initial = processor.cursor();
        var inserted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var transaction = new TransactionTemplate(transactions);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var winner = executor.submit(() -> transaction.executeWithoutResult(status -> {
                processor.apply(initial, finalPage(11, 11), GRACE);
                em.flush();
                inserted.countDown();
                try {
                    assertThat(release.await(12, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(exception);
                }
            }));
            try {
                assertThat(inserted.await(5, TimeUnit.SECONDS)).isTrue();
                var loser = executor.submit(() -> processor.apply(initial, finalPage(12, 12), GRACE));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                int waiting;
                do {
                    waiting = jdbc.queryForObject("select count(*)::int from pg_stat_activity "
                        + "where wait_event_type = 'Lock' and query ilike '%insert%manual_refund_scan_cursor%'", Integer.class);
                    if (waiting == 0) {
                        Thread.sleep(20);
                    }
                } while (waiting == 0 && System.nanoTime() < deadline);
                assertThat(waiting).isPositive();
                release.countDown();
                assertThatThrownBy(() -> loser.get(5, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(DataIntegrityViolationException.class);
            } finally {
                release.countDown();
            }
            winner.get(5, TimeUnit.SECONDS);
        }

        assertThat(observations.findById(11L)).isPresent();
        assertThat(observations.findById(12L)).isEmpty();
        assertThat(processor.cursor().generation()).isEqualTo(initial.generation() + 1);
    }

    @Test
    void capturesActualPostgresCostForTheBoundedOrderSideLookups() {
        createOrder(1);
        processor.apply(processor.cursor(), finalPage(11, 11), GRACE);

        for (String select : new String[] {
            "select id, order_id, payment_id, type, status, failure_code from orders.claim where id in (11, 12)",
            "select id from orders.orders where id in (1, 2)",
            "select claim_id, payment_id, order_id, reason, source_status, first_observed_at, last_observed_at, visible "
                + "from orders.manual_refund_observation where visible order by claim_id desc offset 0 limit 100",
            "select count(*) from orders.manual_refund_observation where visible"
        }) {
            var plan = jdbc.queryForList("explain (analyze, buffers) " + select, String.class);
            String reportedPlan = String.join("\n", plan);
            assertThat(reportedPlan).contains("actual time=", "Buffers:", "Execution Time:");
            System.out.println(reportedPlan);
        }
    }
}
