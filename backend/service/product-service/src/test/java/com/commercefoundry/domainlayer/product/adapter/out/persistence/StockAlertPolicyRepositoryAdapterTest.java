package com.commercefoundry.domainlayer.product.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.item.StockAlertAdminItem;
import com.commercefoundry.domainlayer.product.adapter.in.admin.presenter.StockAlertAdminPresenter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ReorderSnapshotStateEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ReorderSuggestionEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.SkuEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.StockEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ReorderSnapshotStateRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ReorderSuggestionRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.SkuRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.StockAlertPolicyRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.StockRepository;
import com.commercefoundry.domainlayer.product.application.mapper.ProductMapperImpl;
import com.commercefoundry.domainlayer.product.application.mapper.SkuMapperImpl;
import com.commercefoundry.domainlayer.product.application.mapper.StockAlertPolicyMapperImpl;
import com.commercefoundry.domainlayer.product.application.port.out.StockAlertPolicyRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.query.StockAlertQueryResult;
import com.commercefoundry.domainlayer.product.application.service.StockAlertAdminFacade;
import com.commercefoundry.domainlayer.product.application.service.processor.StockAlertAuditProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.StockAlertProcessor;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.domainlayer.product.domain.model.StockAlertPolicy;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import com.commercefoundry.global.config.ProductServiceFeaturesConfig;
import com.commercefoundry.global.properties.StockAlertVelocityThresholdProperties;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.ProductInventoryTestPostgres;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.hibernate.SessionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** PostgreSQL 17의 실제 JOIN/count, 생성·수정·삭제와 SKU 잠금 직렬화를 검증한다. */
@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(ProductInventoryTestPostgres.RESOURCE_LOCK)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=product",
    "spring.jpa.properties.hibernate.generate_statistics=true"})
@Import({QuerydslConfigurer.class, ProductServiceFeaturesConfig.class, StockAlertPolicyRepositoryAdapter.class, StockAlertPolicyMapperImpl.class,
    ProductRepositoryAdapter.class, ProductMapperImpl.class, SkuRepositoryAdapter.class, SkuMapperImpl.class, StockAlertProcessor.class,
    StockAlertAdminFacade.class, StockAlertAdminPresenter.class, StockAlertAuditProcessor.class, ReorderSnapshotAdapter.class,
    StockAlertPolicyRepositoryAdapterTest.ClockConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class StockAlertPolicyRepositoryAdapterTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = ProductInventoryTestPostgres.container();

    @TestConfiguration
    @EnableConfigurationProperties(StockAlertVelocityThresholdProperties.class)
    static class ClockConfig {
        @Bean Clock clock() { return Clock.systemUTC(); }
    }

    @Autowired private ProductRepository products;
    @Autowired private SkuRepository skus;
    @Autowired private StockRepository stocks;
    @Autowired private StockAlertPolicyRepository policies;
    @Autowired private ReorderSnapshotStateRepository snapshotStates;
    @Autowired private ReorderSuggestionRepository suggestions;
    @Autowired private StockAlertPolicyRepositoryPort port;
    @Autowired private StockAlertAdminFacade facade;
    @Autowired private TransactionTemplate transactions;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        ProductInventoryTestPostgres.assertNoCommittedFixtures(jdbc);
        products.saveAllAndFlush(List.of(product(1, true, false), product(2, false, false), product(3, false, true)));
        for (long id = 1; id <= 7; id++) {
            skus.saveAndFlush(SkuEntity.builder().id(id).productId(id == 5 ? 2L : id == 6 ? 3L : 1L).optionValueKey(String.valueOf(id))
                .saleStatus(id == 5 ? SaleStatus.STOP_SELLING : SaleStatus.ON_SALE).additionalPriceCurrency(CurrencyCode.KRW).build());
            if (id != 1) {
                stocks.saveAndFlush(StockEntity.builder().skuId(id).stockManaged(id != 4).availableQuantity(id == 2 ? 2 : id == 3 ? 3 : id == 5 ? 1 : 0).build());
            }
            if (id != 7) {
                long skuId = id;
                transactions.executeWithoutResult(status -> port.save(StockAlertPolicy.configure(skuId, skuId == 1 || skuId == 6 ? 0 : 2, false)));
            }
        }
    }

    @AfterEach
    void tearDown() {
        suggestions.deleteAllInBatch();
        snapshotStates.deleteAllInBatch();
        policies.deleteAllInBatch();
        stocks.deleteAllInBatch();
        skus.deleteAllInBatch();
        products.deleteAllInBatch();
        ProductInventoryTestPostgres.assertNoCommittedFixtures(jdbc);
    }

    @Test
    void queryUsesDefaultsAndSameEligibilityForPageAndCount() {
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        var first = facade.getLowStocks(0, 2);
        assertThat(statistics.getPrepareStatementCount()).as("스냅숏 상태 · 목록 · count만 조회하며 SKU별 단건 조회를 하지 않는다").isEqualTo(3);
        assertThat(first.totalElements()).isEqualTo(3);
        assertThat(first.contents()).extracting(item -> item.skuId()).containsExactly("1", "5");
        assertThat(first.contents().getFirst().availableQuantity()).isZero();
        assertThat(first.contents().get(1).productVisible()).isFalse();
        assertThat(first.contents().get(1).skuSaleStatus().code()).isEqualTo("STOP_SELLING");
        assertThat(facade.getLowStocks(1, 2).contents()).extracting(item -> item.skuId()).containsExactly("2");
        assertThat(facade.getLowStocks(2, 2).totalElements()).isEqualTo(3);
        assertThat(facade.getLowStocks(2, 2).contents()).isEmpty();
    }

    @Test
    void cursorUsesIdOrderSameEligibilityAndOneSelectWithoutCount() {
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        var first = port.findLowStocksAfter(0, 2, false);
        assertThat(statistics.getPrepareStatementCount()).isOne();
        assertThat(first).extracting(row -> row.skuId()).containsExactly(1L, 2L);
        assertThat(first).extracting(row -> row.availableQuantity()).containsExactly(0L, 2L);
        assertThat(port.findLowStocksAfter(2, 2, false)).extracting(row -> row.skuId()).containsExactly(5L);
        assertThat(port.findLowStocksAfter(5, 2, false)).isEmpty();
        assertThat(port.findLowStocksAfter(Long.MAX_VALUE, 101, false)).isEmpty();
        assertThat(port.findLowStocksAfter(0, 101, false)).extracting(row -> row.skuId()).containsExactly(1L, 2L, 5L);
    }

    @Test
    void tighteningOneSkuPolicyUpdatesBothListsWithoutChangingItsSiblingOrStock() {
        // SKU 1과 2는 같은 상품이다. SKU 2의 가용 수량은 2, SKU 1은 재고 행이 없어 0이다.
        facade.setPolicy(2, 1, null, 7);

        assertThat(port.findBySkuId(2)).get().extracting(StockAlertPolicy::thresholdQuantity).isEqualTo(1L);
        assertThat(port.findBySkuId(1)).get().extracting(StockAlertPolicy::thresholdQuantity).isEqualTo(0L);
        var page = facade.getLowStocks(0, 10);
        assertThat(page.totalElements()).isEqualTo(2);
        assertThat(page.contents()).extracting(StockAlertAdminItem::skuId).containsExactly("1", "5");
        assertThat(port.findLowStocksAfter(0, 10, false)).extracting(StockAlertQueryResult::skuId).containsExactly(1L, 5L);
        var stock = stocks.findById(2L).orElseThrow();
        assertThat(stock.getAvailableQuantity()).isEqualTo(2);
        assertThat(stock.isStockManaged()).isTrue();
        assertThat(stocks.findById(1L)).isEmpty();
    }

    @Test
    void firstConcurrentRegistrationsKeepOnePolicyAndPreserveStock() throws Exception {
        facade.getPolicy(7);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> { start.await(10, TimeUnit.SECONDS); return facade.setPolicy(7, 1, null, 7); });
            var two = pool.submit(() -> { start.await(10, TimeUnit.SECONDS); return facade.setPolicy(7, 2, null, 8); });
            start.countDown();
            assertThat(one.get(20, TimeUnit.SECONDS).enabled()).isTrue();
            assertThat(two.get(20, TimeUnit.SECONDS).enabled()).isTrue();
        }
        assertThat(policies.findAll().stream().filter(policy -> policy.getSkuId() == 7)).hasSize(1);
        assertThat(facade.getPolicy(7).thresholdQuantity()).isIn(1L, 2L);
        assertThat(stocks.findById(7L).orElseThrow().getAvailableQuantity()).isZero();
    }

    @Test
    void clearWaitsForInFlightSetAndDoesNotResurrectPolicy() throws Exception {
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var deleting = new CountDownLatch(1);
        var deleted = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var set = pool.submit(() -> transactions.executeWithoutResult(status -> {
                facade.setPolicy(2, 9, null, 7);
                locked.countDown();
                await(release);
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            var clear = pool.submit(() -> { deleting.countDown(); facade.clearPolicy(2, 8); deleted.countDown(); });
            assertThat(deleting.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(deleted.await(100, TimeUnit.MILLISECONDS)).isFalse();
            release.countDown();
            set.get(20, TimeUnit.SECONDS);
            clear.get(20, TimeUnit.SECONDS);
        } finally {
            release.countDown();
        }
        assertThat(facade.getPolicy(2).enabled()).isFalse();
        assertThat(stocks.findById(2L).orElseThrow().getAvailableQuantity()).isEqualTo(2);
    }

    @Test
    void freshSnapshotAppliesVelocityOnlyToOptedInSkusWithSamePageCountAndCursor() {
        // 기존 대상: SKU 1(가용 0, 기준 0) · 2(가용 2, 기준 2) · 5(가용 1, 기준 2). SKU 3 은 가용 3 > 기준 2 라 대상이 아니다.
        optIn(1, 0);
        optIn(3, 2);
        optIn(5, 2);
        suggestion(1, null);
        suggestion(2, 100L);
        suggestion(3, 3L);
        suggestion(5, 1L);
        snapshotCalculatedAt(Instant.now());

        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        var page = facade.getLowStocks(0, 10);
        assertThat(statistics.getPrepareStatementCount()).as("스냅숏 상태 · 목록 · count 셋뿐이다").isEqualTo(3);
        assertThat(page.totalElements()).isEqualTo(4);
        assertThat(page.contents()).extracting(StockAlertAdminItem::skuId, StockAlertAdminItem::availableQuantity, StockAlertAdminItem::thresholdQuantity,
                StockAlertAdminItem::configuredThresholdQuantity, StockAlertAdminItem::velocityThresholdQuantity, item -> item.thresholdBasis().code())
            .as("opt-in 아닌 SKU 2 는 속도 값 100 이 있어도 고정 기준, 납기 없는 SKU 1 · 고정보다 작은 SKU 5 도 고정 기준")
            .containsExactly(
                tuple("1", 0L, 0L, 0L, null, "FIXED"), tuple("5", 1L, 2L, 2L, 1L, "FIXED"),
                tuple("2", 2L, 2L, 2L, null, "FIXED"), tuple("3", 3L, 3L, 2L, 3L, "SALES_VELOCITY"));
        assertThat(facade.getLowStocks(1, 3).contents()).extracting(StockAlertAdminItem::skuId).containsExactly("3");
        assertThat(port.findLowStocksAfter(0, 10, true)).extracting(StockAlertQueryResult::skuId, StockAlertQueryResult::thresholdQuantity)
            .containsExactly(tuple(1L, 0L), tuple(2L, 2L), tuple(3L, 3L), tuple(5L, 2L));
        assertThat(stocks.findById(3L).orElseThrow().getAvailableQuantity()).as("재고는 읽기만 한다").isEqualTo(3);
    }

    @Test
    void staleOrMissingSnapshotFallsBackToFixedThresholdForEverySku() {
        optIn(3, 2);
        suggestion(3, 3L);
        assertThat(facade.getLowStocks(0, 10).contents()).as("상태 행 없음").extracting(StockAlertAdminItem::skuId).containsExactly("1", "5", "2");

        snapshotCalculatedAt(Instant.now().minus(Duration.ofHours(6)).minusSeconds(5));
        var stale = facade.getLowStocks(0, 10);
        assertThat(stale.totalElements()).isEqualTo(3);
        assertThat(stale.contents()).extracting(StockAlertAdminItem::skuId).containsExactly("1", "5", "2");
        assertThat(stale.contents()).allSatisfy(item -> {
            assertThat(item.velocityThresholdQuantity()).isNull();
            assertThat(item.thresholdQuantity()).isEqualTo(item.configuredThresholdQuantity());
            assertThat(item.thresholdBasis().code()).isEqualTo("FIXED");
        });
    }

    @Test
    void omittedVelocityFlagKeepsStoredOptInAndExplicitValueReplacesIt() {
        assertThat(facade.setPolicy(2, 3, true, 7).velocityThresholdEnabled()).isTrue();
        assertThat(facade.setPolicy(2, 4, null, 7).velocityThresholdEnabled()).as("기준 수량만 다시 저장해도 유지").isTrue();
        assertThat(facade.getPolicy(2).thresholdQuantity()).isEqualTo(4L);
        assertThat(facade.setPolicy(2, 4, false, 7).velocityThresholdEnabled()).isFalse();
        assertThat(facade.setPolicy(7, 1, null, 7).velocityThresholdEnabled()).as("신규는 꺼짐").isFalse();
        assertThat(stocks.findById(2L).orElseThrow().getAvailableQuantity()).isEqualTo(2);
    }

    private void optIn(long skuId, long threshold) {
        transactions.executeWithoutResult(status -> port.save(StockAlertPolicy.configure(skuId, threshold, true)));
    }

    private void suggestion(long skuId, Long reorderPoint) {
        boolean leadTime = reorderPoint != null;
        suggestions.saveAndFlush(ReorderSuggestionEntity.builder().skuId(skuId).availableQuantity(0).netSoldQuantity(10).effectiveDays(28)
            .leadTimeDays(leadTime ? 14 : null).leadTimeSource(leadTime ? StockReorderPolicy.LeadTimeSource.SKU : StockReorderPolicy.LeadTimeSource.NONE)
            .reorderPointQuantity(reorderPoint).recommendedQuantity(leadTime ? 0L : null)
            .status(leadTime ? StockReorderPolicy.Status.SUFFICIENT : StockReorderPolicy.Status.LEAD_TIME_MISSING)
            .statusRank(leadTime ? 2 : 1).uncertainties("").build());
    }

    private void snapshotCalculatedAt(Instant calculatedAt) {
        snapshotStates.saveAndFlush(ReorderSnapshotStateEntity.builder().name(ReorderSnapshotStateEntity.DEFAULT_NAME).calculatedAt(calculatedAt)
            .salesWindowDays(28).safetyDays(7).coverDays(14).skuCount(4).build());
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) { throw new IllegalStateException("release timeout"); }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    private static ProductEntity product(long id, boolean visible, boolean deleted) {
        return ProductEntity.builder().id(id).categoryId(1L).name("상품" + id).visible(visible)
            .saleStatus(deleted || !visible ? SaleStatus.STOP_SELLING : SaleStatus.ON_SALE)
            .salePriceAmount(1000).salePriceCurrency(CurrencyCode.KRW).deletedAt(deleted ? Instant.now() : null).build();
    }
}
