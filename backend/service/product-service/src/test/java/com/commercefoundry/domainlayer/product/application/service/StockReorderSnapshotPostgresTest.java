package com.commercefoundry.domainlayer.product.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.doAnswer;

import com.commercefoundry.domainlayer.product.adapter.in.admin.presenter.StockReorderAdminPresenter;
import com.commercefoundry.domainlayer.product.adapter.in.internal.presenter.StockReorderExplanationInternalPresenter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.ProductOptionRepositoryAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.ReorderSnapshotAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.StockReorderSourceAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductOptionGroupEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductOptionValueEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ReorderSnapshotStateEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ReorderSuggestionEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.SkuEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.StockAlertPolicyEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.StockEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductOptionGroupRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductOptionValueRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ReorderSnapshotStateRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ReorderSuggestionRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.SkuRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.StockAlertPolicyRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.StockRepository;
import com.commercefoundry.domainlayer.product.application.exception.StockReorderErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.StockReorderException;
import com.commercefoundry.domainlayer.product.application.info.StockReorderInfo;
import com.commercefoundry.domainlayer.product.application.mapper.ProductOptionMapperImpl;
import com.commercefoundry.domainlayer.product.application.port.in.StockReorderExplanationInternalUseCase;
import com.commercefoundry.domainlayer.product.application.port.in.StockReorderSuggestionAdminUseCase;
import com.commercefoundry.domainlayer.product.application.port.out.StockReorderExplanationListPort;
import com.commercefoundry.domainlayer.product.application.port.out.query.StockAlertQueryResult;
import com.commercefoundry.domainlayer.product.application.service.processor.StockReorderExplanationListProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.StockReorderSnapshotProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.StockReorderSuggestionProcessor;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import com.commercefoundry.global.config.ProductServiceFeaturesConfig;
import com.commercefoundry.global.properties.StockReorderProperties;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import jakarta.persistence.EntityManagerFactory;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** PostgreSQL 17 스냅숏 스키마에서 판매 집계(확정 · 해제 · 기간 밖 · 코호트 복원) → 산식 → 스냅숏 교체와 STALE · BUSY 건너뛰기를 확인한다. */
@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=product"})
@Import({QuerydslConfigurer.class, ProductServiceFeaturesConfig.class, StockReorderSourceAdapter.class, ReorderSnapshotAdapter.class,
    StockReorderSnapshotProcessor.class, StockReorderSnapshotFacade.class, StockReorderSuggestionProcessor.class,
    StockReorderExplanationInternalFacade.class, StockReorderExplanationInternalPresenter.class, StockReorderSnapshotPostgresTest.ClockConfig.class,
    StockReorderSuggestionAdminFacade.class, StockReorderExplanationListProcessor.class,
    StockReorderAdminPresenter.class, ProductOptionRepositoryAdapter.class, ProductOptionMapperImpl.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class StockReorderSnapshotPostgresTest {

    private static final Instant NOW = Instant.parse("2026-11-29T00:00:00Z");
    private static final StockReorderPolicy.Settings SETTINGS = new StockReorderPolicy.Settings(28, null, 7, 14, 5);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/product-schema.sql");

    @TestConfiguration
    @EnableConfigurationProperties(StockReorderProperties.class)
    static class ClockConfig {
        @Bean Clock clock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
    }

    @Autowired private ProductRepository products;
    @Autowired private ProductOptionGroupRepository optionGroups;
    @Autowired private ProductOptionValueRepository optionValues;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @Autowired private StockReorderSuggestionAdminUseCase suggestionList;
    @Autowired private SkuRepository skus;
    @Autowired private StockRepository stocks;
    @Autowired private StockAlertPolicyRepository alertPolicies;
    @Autowired private ReorderSuggestionRepository suggestions;
    @Autowired private ReorderSnapshotStateRepository states;
    @Autowired private StockReorderSnapshotFacade facade;
    @Autowired private StockReorderExplanationInternalUseCase explanationInput;
    @Autowired private TransactionTemplate transactions;
    @Autowired private DataSource dataSource;
    @MockitoBean private StockReorderExplanationListPort explanations;
    @MockitoSpyBean private ReorderSnapshotAdapter snapshotAdapter;

    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
        products.saveAllAndFlush(List.of(product(1, false), product(2, true)));
        for (long id = 1; id <= 5; id++) {
            skus.saveAndFlush(SkuEntity.builder().id(id).productId(id == 3 ? 2L : 1L).optionValueKey(String.valueOf(id))
                .saleStatus(SaleStatus.ON_SALE).additionalPriceCurrency(CurrencyCode.KRW).build());
        }
        stocks.saveAllAndFlush(List.of(stock(1, true, 30), stock(2, false, 0), stock(3, true, 1), stock(5, true, 9)));
        jdbc.update("update product.sku set created_at = ?", at(Duration.ofDays(400)));

        // SKU 1: 납기 14 · 입고 예정 10(10일 전 입력) · 5일 전 입고 조정 → 입고 예정이 낡았을 수 있음
        jdbc.update("insert into product.sku_reorder_setting (sku_id, created_at, updated_at, lead_time_days, incoming_quantity, incoming_updated_at)"
            + " values (1, now(), now(), 14, 10, ?)", at(Duration.ofDays(10)));
        // SKU 4: 설정만 있고 판매 · 재고 행 없음
        jdbc.update("insert into product.sku_reorder_setting (sku_id, created_at, updated_at, lead_time_days) values (4, now(), now(), 7)");
        jdbc.update("insert into product.stock_adjustment_history (id, created_at, updated_at, admin_member_id, after_quantity, after_stock_managed,"
            + " before_quantity, before_stock_managed, delta, reason, sku_id) values (1, ?, ?, 7, 30, true, 20, true, 10, 'RESTOCK', 1)",
            at(Duration.ofDays(5)), at(Duration.ofDays(5)));

        confirmed(101, 1, 40, Duration.ofDays(2));   // 최근 7일
        confirmed(102, 1, 20, Duration.ofDays(10));  // 직전 7일
        confirmed(103, 1, 100, Duration.ofDays(40)); // 기간 밖
        released(104, 1, 50);                        // 결제 전 해제
        confirmed(105, 2, 10, Duration.ofDays(3));   // 무제한 SKU
        confirmed(106, 3, 10, Duration.ofDays(3));   // 삭제 상품 SKU
        restored(201, 101, 1, 4);                    // 최근 판매 4개 반품 복원
        restored(202, 103, 1, 30);                   // 기간 밖 선점의 복원은 빼지 않는다
    }

    @AfterEach
    void tearDown() {
        for (String table : List.of("reorder_suggestion", "reorder_snapshot_state", "stock_restoration_item", "stock_restoration", "stock_reservation_item",
            "stock_reservation", "stock_adjustment_history", "sku_reorder_setting", "stock_alert_policy", "stock", "sku",
            "product_option_value", "product_option_group", "product")) {
            jdbc.update("delete from product." + table);
        }
    }

    @Test
    void recalculatesFromConfirmedSalesMinusCohortRestorationsForEligibleSkusOnly() {
        StockReorderInfo.Recalculation result = facade.recalculate(SETTINGS);

        assertThat(result.replaced()).isTrue();
        assertThat(result.calculatedAt()).isEqualTo(NOW);
        assertThat(suggestions.findAll()).extracting(ReorderSuggestionEntity::getSkuId).containsExactlyInAnyOrder(1L, 4L);

        ReorderSuggestionEntity first = suggestions.findById(1L).orElseThrow();
        assertThat(first.getNetSoldQuantity()).isEqualTo(56);
        assertThat(first.getRecentSoldQuantity()).isEqualTo(36);
        assertThat(first.getPreviousSoldQuantity()).isEqualTo(20);
        assertThat(first.getAvailableQuantity()).isEqualTo(30);
        assertThat(first.getReorderPointQuantity()).isEqualTo(42);
        assertThat(first.getRecommendedQuantity()).isEqualTo(30);
        assertThat(first.getDaysOfCover()).isEqualTo(15);
        assertThat(first.getStatus()).isEqualTo(StockReorderPolicy.Status.REORDER_NOW);
        assertThat(first.getStatusRank()).isZero();
        assertThat(first.getUncertainties()).isEqualTo("INCOMING_POSSIBLY_STALE");

        ReorderSuggestionEntity settingOnly = suggestions.findById(4L).orElseThrow();
        assertThat(settingOnly.getAvailableQuantity()).as("재고 행이 없으면 0").isZero();
        assertThat(settingOnly.getStatus()).isEqualTo(StockReorderPolicy.Status.NO_RECENT_SALES);
        assertThat(settingOnly.getRecommendedQuantity()).isZero();
        assertThat(settingOnly.getUncertainties()).isEqualTo("INCOMING_UNKNOWN");

        var state = states.findById("DEFAULT").orElseThrow();
        assertThat(state.getCalculatedAt()).isEqualTo(NOW);
        assertThat(state.getSkuCount()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select available_quantity from product.stock where sku_id = 1", Long.class)).as("재고는 그대로").isEqualTo(30);
    }

    @Test
    @DisplayName("같은 SKU의 28일 순판매 스냅숏과 현재 가용 재고를 대조하고 순판매 0과 관측 행 부재를 구분한다")
    void reconcilesSalesWindowAndLiveAvailabilityBySkuWithoutTreatingMissingSalesAsZero() {
        alertPolicies.saveAllAndFlush(List.of(
            StockAlertPolicyEntity.builder().skuId(1L).thresholdQuantity(10).build(),
            StockAlertPolicyEntity.builder().skuId(4L).thresholdQuantity(10).build(),
            StockAlertPolicyEntity.builder().skuId(5L).thresholdQuantity(10).build()));
        stocks.saveAndFlush(stock(4, true, 2));
        confirmed(107, 1, 11, Duration.ofDays(28).plusNanos(1_000));
        confirmed(108, 1, 7, Duration.ofDays(28));
        confirmed(109, 1, 13, Duration.ZERO);
        confirmed(110, 4, 3, Duration.ofDays(1));
        restored(203, 110, 4, 3);

        var generation = facade.recalculate(SETTINGS);
        assertThat(generation.replaced()).isTrue();
        assertThat(generation.calculatedAt()).isEqualTo(NOW);
        assertThat(alertPolicies.findLowStocksAfter(0, 10, false)).extracting(StockAlertQueryResult::skuId)
            .containsExactly(4L, 5L);

        jdbc.update("update product.stock set available_quantity = 3 where sku_id = 1");

        var live = alertPolicies.findLowStocksAfter(0, 10, false);
        assertThat(live).extracting(StockAlertQueryResult::skuId, StockAlertQueryResult::availableQuantity,
                StockAlertQueryResult::thresholdQuantity)
            .containsExactly(tuple(1L, 3L, 10L), tuple(4L, 2L, 10L), tuple(5L, 9L, 10L));

        var observedSales = explanationInput.getExplanationInput(live.getFirst().skuId(), generation.calculatedAt());
        assertThat(observedSales.skuId()).isEqualTo("1");
        assertThat(observedSales.calculatedAt()).isEqualTo(NOW);
        assertThat(observedSales.salesWindowDays()).isEqualTo(28);
        assertThat(observedSales.netSoldQuantity()).as("기존 순판매 56개와 창 시작에 확정된 7개만 포함").isEqualTo(63);
        assertThat(observedSales.availableQuantity()).as("스냅숏 계산 시점의 가용 재고").isEqualTo(30);

        var observedZero = explanationInput.getExplanationInput(4L, generation.calculatedAt());
        assertThat(observedZero.skuId()).isEqualTo("4");
        assertThat(observedZero.netSoldQuantity()).as("확정 판매 3개가 모두 복원된 SKU").isZero();
        assertThatThrownBy(() -> explanationInput.getExplanationInput(5L, generation.calculatedAt()))
            .isInstanceOfSatisfying(StockReorderException.class,
                failure -> assertThat(failure.getErrorCode()).isEqualTo(StockReorderErrorCode.EXPLANATION_INPUT_NOT_FOUND));
    }

    @Test
    void readsTwentySuggestionsAcrossProductsWithTwoOptionQueriesAndCurrentNames() {
        products.saveAndFlush(product(3, false));
        optionGroups.saveAllAndFlush(List.of(
            optionGroup(11, 1, "색상", 2, true),
            optionGroup(12, 1, "사이즈", 1, false),
            optionGroup(13, 1, "소재", 1, false),
            optionGroup(14, 3, "핏", 0, false)));
        optionValues.saveAllAndFlush(List.of(
            optionValue(21, 11, 1, "빨강", false),
            optionValue(22, 13, 1, "면", true)));
        for (int i = 0; i < 20; i++) {
            long skuId = 100 + i;
            long valueId = 30 + i;
            long productId = i < 10 ? 1 : 3;
            String key = String.valueOf(valueId);
            if (i == 10) {
                key = "";
            } else {
                optionValues.saveAndFlush(optionValue(valueId, i < 10 ? 12 : 14, productId, "값 " + i, false));
                if (i == 0) {
                    key = "21,22," + key;
                }
            }
            skus.saveAndFlush(SkuEntity.builder().id(skuId).productId(productId).optionValueKey(key)
                .saleStatus(SaleStatus.ON_SALE).additionalPriceCurrency(CurrencyCode.KRW).build());
            suggestions.saveAndFlush(ReorderSuggestionEntity.builder().skuId(skuId).availableQuantity(3).netSoldQuantity(7)
                .effectiveDays(28).daysOfCover(4L).leadTimeDays(14).leadTimeSource(StockReorderPolicy.LeadTimeSource.SKU)
                .reorderPointQuantity(8L).recommendedQuantity(10L).status(StockReorderPolicy.Status.REORDER_NOW).uncertainties("").build());
        }
        states.saveAndFlush(ReorderSnapshotStateEntity.builder().name(ReorderSnapshotStateEntity.DEFAULT_NAME).calculatedAt(NOW)
            .salesWindowDays(28).safetyDays(7).coverDays(14).skuCount(20).build());

        var stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        boolean wasEnabled = stats.isStatisticsEnabled();
        stats.setStatisticsEnabled(true);
        try {
            stats.clear();
            assertThat(suggestionList.getSuggestions(null, 0, 1, 7L).suggestions().contents()).hasSize(1);
            assertThat(stats.getPrepareStatementCount()).as("상태 1 · 목록 1 · count 1 · 옵션 값 1 · 그룹 1").isEqualTo(5);
            stats.clear();
            var before = suggestionList.getSuggestions(null, 0, 20, 7L);
            assertThat(stats.getPrepareStatementCount()).as("20행에도 조회 수는 같다").isEqualTo(5);
            assertThat(before.suggestions().totalElements()).isEqualTo(20);
            var rows = before.suggestions().contents();
            assertThat(rows).hasSize(20);
            assertThat(rows.getFirst().optionName()).isEqualTo("사이즈: 값 0 · 소재: 면 · 색상: 빨강");
            assertThat(rows.get(10).optionName()).isNull();
            assertThat(rows.getLast().optionName()).isEqualTo("핏: 값 19");

            jdbc.update("update product.product_option_group set name = ?, display_order = 0 where id = 11", "색");
            jdbc.update("update product.product_option_value set name = ? where id = 21", "장미");
            var after = suggestionList.getSuggestions(null, 0, 20, 7L);
            var updatedRows = after.suggestions().contents();
            assertThat(updatedRows.getFirst().optionName()).isEqualTo("색: 장미 · 사이즈: 값 0 · 소재: 면");
            assertThat(updatedRows.getFirst()).usingRecursiveComparison().ignoringFields("optionName").isEqualTo(rows.getFirst());
            assertThat(updatedRows.subList(1, 20)).containsExactlyElementsOf(rows.subList(1, 20));
            assertThat(after.calculatedAt()).isEqualTo(before.calculatedAt());
            assertThat(after.stale()).isEqualTo(before.stale());
        } finally {
            stats.setStatisticsEnabled(wasEnabled);
        }
    }

    private static ProductOptionGroupEntity optionGroup(long id, long productId, String name, int order, boolean retired) {
        return ProductOptionGroupEntity.builder().id(id).productId(productId).name(name).displayOrder(order).retiredAt(retired ? NOW : null).build();
    }

    private static ProductOptionValueEntity optionValue(long id, long groupId, long productId, String name, boolean retired) {
        return ProductOptionValueEntity.builder().id(id).optionGroupId(groupId).productId(productId).name(name).retiredAt(retired ? NOW : null).build();
    }

    @Test
    void explanationReadsPersistedSnapshotFromPostgres() {
        assertThat(facade.recalculate(SETTINGS).replaced()).isTrue();

        var input = explanationInput.getExplanationInput(1L, NOW);

        assertThat(input.skuId()).isEqualTo("1");
        assertThat(input.calculatedAt()).isEqualTo(NOW);
        assertThat(input.productName()).isEqualTo("상품1");
        assertThat(input.recentSoldQuantity()).isEqualTo(36);
        assertThat(input.previousSoldQuantity()).isEqualTo(20);
        assertThat(input.recommendedQuantity()).isEqualTo(suggestions.findById(1L).orElseThrow().getRecommendedQuantity());
        assertThat(input.uncertainties()).containsExactly("INCOMING_POSSIBLY_STALE");
        assertThat(explanationInput.getExplanationInput(4L, NOW).incomingQuantity()).isNull();
        assertThatThrownBy(() -> explanationInput.getExplanationInput(1L, NOW.plusNanos(1)))
            .isInstanceOfSatisfying(StockReorderException.class,
                failure -> assertThat(failure.getErrorCode()).isEqualTo(StockReorderErrorCode.SNAPSHOT_CHANGED));
    }

    @Test
    void explanationKeepsTheSelectedGenerationAcrossConcurrentReplacement() throws Exception {
        assertThat(facade.recalculate(SETTINGS).replaced()).isTrue();
        Instant oldGeneration = NOW.minusSeconds(1);
        jdbc.update("update product.reorder_snapshot_state set calculated_at = ?", Timestamp.from(oldGeneration));

        var readingSuggestion = new CountDownLatch(1);
        var replacementCommitted = new CountDownLatch(1);
        ReorderSnapshotAdapter spyTarget = AopTestUtils.getUltimateTargetObject(snapshotAdapter);
        doAnswer(invocation -> {
            readingSuggestion.countDown();
            await(replacementCommitted);
            return invocation.callRealMethod();
        }).when(spyTarget).findExplanationInput(1L);

        try (var pool = Executors.newSingleThreadExecutor()) {
            var oldRead = pool.submit(() -> explanationInput.getExplanationInput(1L, oldGeneration));
            try {
                assertThat(readingSuggestion.await(10, TimeUnit.SECONDS)).isTrue();
                jdbc.update("update product.stock set available_quantity = 55 where sku_id = 1");
                assertThat(facade.recalculate(SETTINGS).replaced()).isTrue();
            } finally {
                replacementCommitted.countDown();
            }

            var old = oldRead.get(20, TimeUnit.SECONDS);
            assertThat(old.calculatedAt()).isEqualTo(oldGeneration);
            assertThat(old.availableQuantity()).isEqualTo(30);
        }

        assertThat(explanationInput.getExplanationInput(1L, NOW).availableQuantity()).isEqualTo(55);
        assertThatThrownBy(() -> explanationInput.getExplanationInput(1L, oldGeneration))
            .isInstanceOfSatisfying(StockReorderException.class,
                failure -> assertThat(failure.getErrorCode()).isEqualTo(StockReorderErrorCode.SNAPSHOT_CHANGED));
    }

    @Test
    void sameCalculationTimeIsStaleAndLeavesSnapshotUnchanged() {
        assertThat(facade.recalculate(SETTINGS).replaced()).isTrue();
        jdbc.update("delete from product.sku_reorder_setting where sku_id = 4");

        StockReorderInfo.Recalculation again = facade.recalculate(SETTINGS);

        assertThat(again.replaced()).isFalse();
        assertThat(again.skipReason()).isEqualTo(StockReorderInfo.SkipReason.STALE);
        assertThat(suggestions.existsById(4L)).as("건너뛴 계산은 스냅숏을 바꾸지 않는다").isTrue();
    }

    @Test
    void lockedStateRowIsBusyWithoutWaiting() throws Exception {
        assertThat(facade.recalculate(SETTINGS).replaced()).isTrue();
        jdbc.update("update product.reorder_snapshot_state set calculated_at = ?", at(Duration.ofDays(1)));
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var holder = pool.submit(() -> transactions.executeWithoutResult(status -> {
                jdbc.queryForList("select name from product.reorder_snapshot_state for update");
                locked.countDown();
                await(release);
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            long started = System.nanoTime();
            StockReorderInfo.Recalculation busy = facade.recalculate(SETTINGS);
            assertThat(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started)).isLessThan(5);
            assertThat(busy.replaced()).isFalse();
            assertThat(busy.skipReason()).isEqualTo(StockReorderInfo.SkipReason.BUSY);
            release.countDown();
            holder.get(20, TimeUnit.SECONDS);
        } finally {
            release.countDown();
        }
        assertThat(states.findById("DEFAULT").orElseThrow().getCalculatedAt()).isEqualTo(NOW.minus(Duration.ofDays(1)));
    }

    private void confirmed(long reservationId, long skuId, int quantity, Duration ago) {
        jdbc.update("insert into product.stock_reservation (id, created_at, updated_at, active_order_id, confirmed_at, expires_at, order_id, status, version)"
            + " values (?, now(), now(), ?, ?, ?, ?, 'CONFIRMED', 0)", reservationId, reservationId, at(ago), at(ago.minusMinutes(-30)), reservationId);
        item(reservationId, skuId, quantity);
    }

    private void released(long reservationId, long skuId, int quantity) {
        jdbc.update("insert into product.stock_reservation (id, created_at, updated_at, expires_at, order_id, status, released_at, release_reason, version)"
            + " values (?, now(), now(), ?, ?, 'RELEASED', ?, 'EXPIRED', 0)", reservationId, at(Duration.ofDays(1)), reservationId, at(Duration.ofDays(1)));
        item(reservationId, skuId, quantity);
    }

    private void item(long reservationId, long skuId, int quantity) {
        jdbc.update("insert into product.stock_reservation_item (id, created_at, updated_at, deducted, quantity, reservation_id, sku_id)"
            + " values (?, now(), now(), true, ?, ?, ?)", reservationId * 10, quantity, reservationId, skuId);
    }

    private void restored(long restorationId, long reservationId, long skuId, int quantity) {
        jdbc.update("insert into product.stock_restoration (id, created_at, updated_at, claim_id, order_id, reason, reservation_id)"
            + " values (?, now(), now(), ?, ?, 'RETURN', ?)", restorationId, restorationId, reservationId, reservationId);
        jdbc.update("insert into product.stock_restoration_item (id, created_at, updated_at, quantity, restoration_id, restored, sku_id)"
            + " values (?, now(), now(), ?, ?, true, ?)", restorationId * 10, quantity, restorationId, skuId);
    }

    private static Timestamp at(Duration ago) {
        return Timestamp.from(NOW.minus(ago));
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) { throw new IllegalStateException("release timeout"); }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    private static StockEntity stock(long skuId, boolean managed, long available) {
        return StockEntity.builder().skuId(skuId).stockManaged(managed).availableQuantity(available).build();
    }

    private static ProductEntity product(long id, boolean deleted) {
        return ProductEntity.builder().id(id).categoryId(1L).name("상품" + id).visible(!deleted)
            .saleStatus(deleted ? SaleStatus.STOP_SELLING : SaleStatus.ON_SALE)
            .salePriceAmount(1000).salePriceCurrency(CurrencyCode.KRW).deletedAt(deleted ? Instant.now() : null).build();
    }
}
