package com.commercefoundry.domainlayer.product.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.commercefoundry.domainlayer.product.adapter.out.event.RestockAlertEventAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.ProductRepositoryAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.RestockAlertSubscriptionRepositoryAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.SkuRepositoryAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.SkuEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.SkuRepository;
import com.commercefoundry.domainlayer.product.application.mapper.ProductMapperImpl;
import com.commercefoundry.domainlayer.product.application.mapper.RestockAlertSubscriptionMapperImpl;
import com.commercefoundry.domainlayer.product.application.mapper.SkuMapperImpl;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.domainlayer.product.domain.model.Stock;
import com.commercefoundry.global.config.ProductServiceFeaturesConfig;
import com.commercefoundry.global.messaging.JpaOutboxStore;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.publish.EventPublisher;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 재입고 트리거의 규모 근거(#229 ③-2b, 중추 결정): 한 SKU 신청자 1,000명이 한 재고 조정 트랜잭션 안에서 outbox 1,000행 쓰기(배치 INSERT, batch_size 50)와
 * 신청 1,000행 삭제(IN 1,000)로 끝나고, 어드민 조정 응답을 오래 붙잡지 않는지 PostgreSQL 17 로 잰다. 측정값은 {@code RESTOCK_TRIGGER_PROBE} 줄로 남긴다.
 *
 * <p>고객 탈퇴 정리(#1927)와 같은 신청 행에서 겹칠 때 뒤에 온 쪽이 앞 커밋을 기다렸다가 오류 없이 끝나는지도 본다.
 */
@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=product",
    "spring.jpa.properties.hibernate.jdbc.batch_size=50", "spring.jpa.properties.hibernate.order_inserts=true"})
@Import({QuerydslConfigurer.class, ProductServiceFeaturesConfig.class, RestockTriggerProcessor.class, RestockAlertSubscriptionRepositoryAdapter.class,
    RestockAlertSubscriptionMapperImpl.class, ProductRepositoryAdapter.class, ProductMapperImpl.class, SkuRepositoryAdapter.class, SkuMapperImpl.class,
    RestockAlertEventAdapter.class, JpaOutboxStore.class, RestockTriggerPostgresTest.Beans.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class RestockTriggerPostgresTest {

    private static final long PRODUCT_ID = 1L;
    private static final long SKU_ID = 11L;
    private static final int SUBSCRIBERS = 1_000;
    /** {@link #setUp} 이 신청을 만든 회원 중 하나. */
    private static final long WITHDRAWN_MEMBER_ID = 50_001L;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/product-schema.sql");

    @TestConfiguration
    static class Beans {
        @Bean Clock clock() { return Clock.systemUTC(); }

        @Bean SnowflakeIdGenerator snowflakeIdGenerator() { return new SnowflakeIdGenerator(0, 0); }

        @Bean EventPublisher eventPublisher(JpaOutboxStore outboxStore, Clock clock) {
            return new EventPublisher(() -> outboxStore, new EventEnvelopeCodec(65_536), "product", clock);
        }
    }

    @Autowired private ProductRepository products;
    @Autowired private SkuRepository skus;
    @Autowired private RestockTriggerProcessor processor;
    @Autowired private RestockAlertSubscriptionRepositoryAdapter subscriptions;
    @Autowired private TransactionTemplate transactions;
    @Autowired private DataSource dataSource;

    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
        products.saveAndFlush(ProductEntity.builder().id(PRODUCT_ID).categoryId(1L).name("상품").visible(true).saleStatus(SaleStatus.ON_SALE)
            .salePriceAmount(1000).salePriceCurrency(CurrencyCode.KRW).build());
        skus.saveAndFlush(SkuEntity.builder().id(SKU_ID).productId(PRODUCT_ID).optionValueKey("").saleStatus(SaleStatus.ON_SALE)
            .additionalPriceCurrency(CurrencyCode.KRW).build());
        Timestamp now = Timestamp.from(Instant.now());
        List<Object[]> rows = new ArrayList<>();
        for (int index = 1; index <= SUBSCRIBERS; index++) {
            rows.add(new Object[]{10_000L + index, now, now, 50_000L + index, SKU_ID});
        }
        jdbc.batchUpdate("insert into product.restock_alert_subscription (id, created_at, updated_at, member_id, sku_id) values (?, ?, ?, ?, ?)", rows);
    }

    @AfterEach
    void tearDown() {
        for (String table : List.of("outbox", "restock_alert_subscription", "sku", "product")) {
            jdbc.update("delete from product." + table);
        }
    }

    @Test
    void thousandSubscribersAreWrittenAndClearedInOneShortTransaction() {
        long started = System.nanoTime();
        Integer triggered = transactions.execute(status -> processor.onAdjusted(new Stock(SKU_ID, true, 0), new Stock(SKU_ID, true, 5)));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        System.out.println("RESTOCK_TRIGGER_PROBE {\"subscribers\":" + SUBSCRIBERS + ",\"elapsedMs\":" + elapsedMs + "}");

        assertThat(triggered).isEqualTo(SUBSCRIBERS);
        assertThat(jdbc.queryForObject("select count(*) from product.outbox where aggregate_type = 'restock-alert'", Long.class)).isEqualTo(SUBSCRIBERS);
        assertThat(jdbc.queryForObject("select count(distinct aggregate_id) from product.outbox", Long.class)).as("회원마다 한 행").isEqualTo(SUBSCRIBERS);
        assertThat(jdbc.queryForObject("select count(*) from product.restock_alert_subscription", Long.class)).isZero();
        assertThat(elapsedMs).as("어드민 조정 트랜잭션 안에서 5초를 넘기지 않는다").isLessThan(5_000);
    }

    @Test
    void failureAfterWritingRollsBackOutboxAndKeepsSubscriptions() {
        try {
            transactions.executeWithoutResult(status -> {
                processor.onAdjusted(new Stock(SKU_ID, true, 0), new Stock(SKU_ID, true, 5));
                throw new IllegalStateException("조정 뒤 단계 실패");
            });
        } catch (IllegalStateException expected) {
            // 조정 트랜잭션이 롤백되는 경우
        }
        assertThat(jdbc.queryForObject("select count(*) from product.outbox", Long.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from product.restock_alert_subscription", Long.class)).isEqualTo(SUBSCRIBERS);
    }

    @Test
    void memberCleanupWaitsForTriggerThenDeletesNothing() {
        Overlap overlap = overlap(this::trigger, this::cleanUpMember);

        assertThat(overlap.first()).isEqualTo(SUBSCRIBERS);
        assertThat(overlap.second()).as("트리거가 이미 지웠다").isZero();
        assertEveryoneTriggeredAndNothingLeft();
    }

    /** 트리거가 정리 커밋 전에 신청을 읽었으면 탈퇴 회원의 트리거도 나간다 — 발송은 operations 의 동의 확인이 막는다. */
    @Test
    void triggerWaitsForMemberCleanupAndFinishesWithoutError() {
        Overlap overlap = overlap(this::cleanUpMember, this::trigger);

        assertThat(overlap.first()).isEqualTo(1);
        assertThat(overlap.second()).isEqualTo(SUBSCRIBERS);
        assertEveryoneTriggeredAndNothingLeft();
    }

    /** 컨슈머 트랜잭션에는 시간 상한이 없다 — 재고 조정이 끝나지 않아도 정리가 끝없이 기다리지 않고 재시도로 넘어간다. */
    @Test
    void memberCleanupStopsWaitingAfterQueryTimeout() {
        transactions.executeWithoutResult(status -> {
            trigger();
            CompletableFuture<Integer> cleanup = CompletableFuture.supplyAsync(() -> transactions.execute(other -> cleanUpMember()));
            assertThatThrownBy(() -> cleanup.orTimeout(15, TimeUnit.SECONDS).join()).hasCauseInstanceOf(QueryTimeoutException.class);
        });
        assertEveryoneTriggeredAndNothingLeft();
    }

    private int trigger() {
        return processor.onAdjusted(new Stock(SKU_ID, true, 0), new Stock(SKU_ID, true, 5));
    }

    private int cleanUpMember() {
        return subscriptions.deleteAllByMember(WITHDRAWN_MEMBER_ID);
    }

    private void assertEveryoneTriggeredAndNothingLeft() {
        assertThat(jdbc.queryForObject("select count(distinct aggregate_id) from product.outbox", Long.class)).isEqualTo(SUBSCRIBERS);
        assertThat(jdbc.queryForObject("select count(*) from product.restock_alert_subscription", Long.class)).isZero();
    }

    /**
     * 첫 작업을 커밋하지 않은 채 두 번째 작업을 다른 연결에서 시작하고, 두 번째가 행 잠금을 기다리는 것을 확인한 뒤 첫 작업을 커밋한다.
     * 대기 조회는 Awaitility 스레드(이 트랜잭션 밖)에서 돈다 — pg_stat_activity 는 한 트랜잭션 안에서 처음 읽은 값을 계속 돌려준다.
     */
    private Overlap overlap(Supplier<Integer> first, Supplier<Integer> second) {
        List<CompletableFuture<Integer>> waiting = new ArrayList<>();
        Integer firstResult = transactions.execute(status -> {
            Integer result = first.get();
            waiting.add(CompletableFuture.supplyAsync(() -> transactions.execute(other -> second.get())));
            await().atMost(10, TimeUnit.SECONDS).until(() -> lockWaiters() == 1);
            return result;
        });
        return new Overlap(firstResult, waiting.getFirst().orTimeout(10, TimeUnit.SECONDS).join());
    }

    private long lockWaiters() {
        return jdbc.queryForObject("select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'", Long.class);
    }

    private record Overlap(int first, int second) {
    }
}
