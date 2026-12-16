package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimOrderSettlementProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Action;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.domainlayer.order.support.ClaimOrderSettlementContract;
import com.commercefoundry.domainlayer.order.support.OrderReturnTestConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 커밋된 스냅숏({@code ddl/order-schema.sql})의 PostgreSQL 에서 같은 계약 + 주문 행 잠금(NOWAIT) 경합을 확인한다 (#695 PR-2) — 새 결정 종류
 * {@code ORDER_SETTLEMENT} 가 스냅숏의 이름 없는 enum check({@code claim_decision_kind_check}) · {@code ck_claim_decision_fields} 를, 정리된 클레임이
 * {@code ck_claim_admin_decision} · {@code ck_claim_cancellation_next_attempt} 를 통과하는지와 두 운영자의 동시 정리는 H2 로 대신할 수 없다.
 */
@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.properties.hibernate.default_schema=orders", "spring.jpa.hibernate.ddl-auto=validate",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false", "commerce.messaging.enabled=false"
})
@Import({OrderReturnTestConfig.class, ClaimOrderSettlementContract.SettlementEnabled.class, QuerydslConfigurer.class, OrderOverdueFulfillmentQueryAdapter.class,
    ClaimOrderSettlementProcessor.class})
class ClaimOrderSettlementPostgresTest extends ClaimOrderSettlementContract {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");

    /** 다른 트랜잭션(고객 요청 · 환불 기록 · 다른 운영자)이 주문을 쥔 동안 정리하면 기다리지 않고 409 ORDER_037 이고, 풀린 뒤 같은 화면으로 다시 보내면 끝난다. */
    @Test
    void settlementLosesToConcurrentOrderLockWithoutChangesThenSucceeds() throws Exception {
        Claim unsettled = unsettledWholeCancellation(OrderStatus.PAID).claim();
        Map<String, Object> before = claimRow(unsettled.id());
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> holder = executor.submit(() -> tx().executeWithoutResult(status -> {
                orders.findByIdForUpdate(unsettled.orderId()).orElseThrow();
                locked.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

            long startedAt = System.nanoTime();
            assertCode(() -> settlement.settle(unsettled.id(), unsettled.version(), Action.CANCEL_ORDER, REASON, ADMIN),
                OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
            // NOWAIT 이면 곧바로 진다 — 기다렸다면 트랜잭션 제한 시간(5초) 뒤에야 실패한다
            assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).as("주문 잠금은 기다리지 않는다").isLessThan(Duration.ofSeconds(2));
            // 미리보기는 잠그지 않아 잠금 중에도 판정한다
            assertThat(settlement.preview(unsettled.id()).action()).isEqualTo(Action.CANCEL_ORDER);
            assertThat(claimRow(unsettled.id())).isEqualTo(before);
            assertThat(decisions(unsettled.id())).isEmpty();

            release.countDown();
            holder.get(10, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            executor.shutdownNow();
        }

        settlement.settle(unsettled.id(), unsettled.version(), Action.CANCEL_ORDER, REASON, ADMIN);
        assertThat(read(unsettled.orderId()).status()).isEqualTo(OrderStatus.CANCELED);
        assertThat(decisions(unsettled.id())).hasSize(1);
    }

    /** 두 운영자가 같은 화면(같은 버전 · 같은 정리 방법)으로 동시에 보내면 한쪽만 저장하고 다른 쪽은 409 ORDER_037 이다 — 결정 이력 · ADMIN 이력은 1행씩이다. */
    @Test
    void concurrentSettlementsStoreOnlyOnce() throws Exception {
        Claim unsettled = unsettledWholeCancellation(OrderStatus.PREPARING).claim();
        CountDownLatch start = new CountDownLatch(1);
        Callable<Claim> settle = () -> {
            start.await(10, TimeUnit.SECONDS);
            return settlement.settle(unsettled.id(), unsettled.version(), Action.CANCEL_ORDER, REASON, ADMIN);
        };
        ExecutorService executor = Executors.newFixedThreadPool(2);
        List<Claim> stored = new ArrayList<>();
        List<OrderErrorCode> refused = new ArrayList<>();
        try {
            List<Future<Claim>> results = List.of(executor.submit(settle), executor.submit(settle));
            start.countDown();
            for (Future<Claim> result : results) {
                try {
                    stored.add(result.get(10, TimeUnit.SECONDS));
                } catch (ExecutionException failure) {
                    assertThat(failure.getCause()).isInstanceOf(OrderException.class);
                    refused.add(((OrderException) failure.getCause()).getErrorCode());
                }
            }
        } finally {
            executor.shutdownNow();
        }

        assertThat(stored).singleElement().satisfies(claim -> assertThat(claim.status()).isEqualTo(Claim.Status.REFUNDED));
        assertThat(refused).containsExactly(OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        assertThat(readClaim(unsettled.id())).isEqualTo(stored.getFirst());
        assertThat(read(unsettled.orderId()).status()).isEqualTo(OrderStatus.CANCELED);
        assertThat(decisions(unsettled.id())).hasSize(1);
        assertThat(adminHistories(unsettled.orderId())).hasSize(1);
    }
}
