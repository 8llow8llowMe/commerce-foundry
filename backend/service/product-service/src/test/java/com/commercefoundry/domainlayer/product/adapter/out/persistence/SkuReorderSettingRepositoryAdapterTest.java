package com.commercefoundry.domainlayer.product.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.product.adapter.in.admin.presenter.StockReorderAdminPresenter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.SkuEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.StockEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.SkuReorderSettingRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.SkuRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.StockRepository;
import com.commercefoundry.domainlayer.product.application.exception.StockReorderErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.StockReorderException;
import com.commercefoundry.domainlayer.product.application.mapper.ProductMapperImpl;
import com.commercefoundry.domainlayer.product.application.mapper.SkuMapperImpl;
import com.commercefoundry.domainlayer.product.application.mapper.SkuReorderSettingMapperImpl;
import com.commercefoundry.domainlayer.product.application.service.StockReorderAdminFacade;
import com.commercefoundry.domainlayer.product.application.service.processor.StockReorderAuditProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.StockReorderSettingProcessor;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.global.config.ProductServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.ProductInventoryTestPostgres;
import java.time.Clock;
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
import org.springframework.beans.factory.annotation.Autowired;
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

/** PostgreSQL 17 스냅숏 스키마에서 생성 · 수정 · 삭제, CHECK 제약, SKU 잠금 직렬화를 검증한다. */
@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(ProductInventoryTestPostgres.RESOURCE_LOCK)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=product"})
@Import({QuerydslConfigurer.class, ProductServiceFeaturesConfig.class, SkuReorderSettingRepositoryAdapter.class, SkuReorderSettingMapperImpl.class,
    ProductRepositoryAdapter.class, ProductMapperImpl.class, SkuRepositoryAdapter.class, SkuMapperImpl.class, StockReorderSettingProcessor.class,
    StockReorderAdminFacade.class, StockReorderAdminPresenter.class, StockReorderAuditProcessor.class, SkuReorderSettingRepositoryAdapterTest.ClockConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SkuReorderSettingRepositoryAdapterTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = ProductInventoryTestPostgres.container();

    @TestConfiguration
    static class ClockConfig {
        @Bean Clock clock() { return Clock.systemUTC(); }
    }

    @Autowired private ProductRepository products;
    @Autowired private SkuRepository skus;
    @Autowired private StockRepository stocks;
    @Autowired private SkuReorderSettingRepository settings;
    @Autowired private StockReorderAdminFacade facade;
    @Autowired private TransactionTemplate transactions;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        ProductInventoryTestPostgres.assertNoCommittedFixtures(jdbc);
        products.saveAllAndFlush(List.of(product(1, false), product(2, true)));
        for (long id = 1; id <= 3; id++) {
            skus.saveAndFlush(SkuEntity.builder().id(id).productId(id == 3 ? 2L : 1L).optionValueKey(String.valueOf(id))
                .saleStatus(SaleStatus.ON_SALE).additionalPriceCurrency(CurrencyCode.KRW).build());
            stocks.saveAndFlush(StockEntity.builder().skuId(id).stockManaged(true).availableQuantity(5).build());
        }
    }

    @AfterEach
    void tearDown() {
        settings.deleteAllInBatch();
        stocks.deleteAllInBatch();
        skus.deleteAllInBatch();
        products.deleteAllInBatch();
        ProductInventoryTestPostgres.assertNoCommittedFixtures(jdbc);
    }

    @Test
    void createUpdateClearPreservesCreatedAtAndStock() {
        var created = facade.setSetting(1, 14, 30L, 7);
        Instant createdAt = settings.findById(1L).orElseThrow().getCreatedAt();
        var updated = facade.setSetting(1, 21, 30L, 7);

        assertThat(updated.leadTimeDays()).isEqualTo(21);
        assertThat(updated.incomingUpdatedAt()).isEqualTo(created.incomingUpdatedAt());
        assertThat(settings.findById(1L).orElseThrow().getCreatedAt()).isEqualTo(createdAt);
        facade.clearSetting(1, 7);
        assertThat(settings.existsById(1L)).isFalse();
        assertThat(stocks.findById(1L).orElseThrow().getAvailableQuantity()).isEqualTo(5);
    }

    @Test
    void deletedProductSkuIsNotFound() {
        assertThatThrownBy(() -> facade.setSetting(3, 14, null, 7)).isInstanceOfSatisfying(StockReorderException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(StockReorderErrorCode.NOT_FOUND_SKU));
        assertThat(settings.existsById(3L)).isFalse();
    }

    @Test
    void databaseChecksRejectRowsOutsideTheDomainRules() {
        facade.setSetting(1, 14, 30L, 7);
        for (String update : List.of(
            "update product.sku_reorder_setting set lead_time_days = 0",
            "update product.sku_reorder_setting set lead_time_days = 366",
            "update product.sku_reorder_setting set incoming_quantity = -1",
            "update product.sku_reorder_setting set incoming_updated_at = null",
            "update product.sku_reorder_setting set lead_time_days = null, incoming_quantity = null, incoming_updated_at = null")) {
            assertThatThrownBy(() -> transactions.executeWithoutResult(status -> jdbc.update(update))).as(update).isNotNull();
        }
        assertThat(facade.getSetting(1).leadTimeDays()).isEqualTo(14);
    }

    @Test
    void firstConcurrentRegistrationsKeepOneSetting() throws Exception {
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> { start.await(10, TimeUnit.SECONDS); return facade.setSetting(2, 10, null, 7); });
            var two = pool.submit(() -> { start.await(10, TimeUnit.SECONDS); return facade.setSetting(2, 20, null, 8); });
            start.countDown();
            assertThat(one.get(20, TimeUnit.SECONDS).configured()).isTrue();
            assertThat(two.get(20, TimeUnit.SECONDS).configured()).isTrue();
        }
        assertThat(settings.findAll().stream().filter(setting -> setting.getSkuId() == 2)).hasSize(1);
        assertThat(facade.getSetting(2).leadTimeDays()).isIn(10, 20);
    }

    @Test
    void clearWaitsForInFlightSetAndDoesNotResurrectSetting() throws Exception {
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var deleting = new CountDownLatch(1);
        var deleted = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var set = pool.submit(() -> transactions.executeWithoutResult(status -> {
                facade.setSetting(2, 9, 4L, 7);
                locked.countDown();
                await(release);
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            var clear = pool.submit(() -> { deleting.countDown(); facade.clearSetting(2, 8); deleted.countDown(); });
            assertThat(deleting.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(deleted.await(100, TimeUnit.MILLISECONDS)).isFalse();
            release.countDown();
            set.get(20, TimeUnit.SECONDS);
            clear.get(20, TimeUnit.SECONDS);
        } finally {
            release.countDown();
        }
        assertThat(facade.getSetting(2).configured()).isFalse();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) { throw new IllegalStateException("release timeout"); }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    private static ProductEntity product(long id, boolean deleted) {
        return ProductEntity.builder().id(id).categoryId(1L).name("상품" + id).visible(!deleted)
            .saleStatus(deleted ? SaleStatus.STOP_SELLING : SaleStatus.ON_SALE)
            .salePriceAmount(1000).salePriceCurrency(CurrencyCode.KRW).deletedAt(deleted ? Instant.now() : null).build();
    }
}
