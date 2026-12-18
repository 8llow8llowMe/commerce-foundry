package com.commercefoundry;

import static com.commercefoundry.domainlayer.product.application.exception.PriceSourceSnapshotReadException.Reason.CALLER_TRANSACTION_REQUIRED;
import static com.commercefoundry.domainlayer.product.application.exception.PriceSourceSnapshotReadException.Reason.PRODUCT_MISSING;
import static com.commercefoundry.domainlayer.product.application.exception.PriceSourceSnapshotReadException.Reason.ROW_LIMIT_EXCEEDED;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.domainlayer.category.adapter.out.persistence.CategoryRepositoryAdapter;
import com.commercefoundry.domainlayer.category.application.mapper.CategoryMapperImpl;
import com.commercefoundry.domainlayer.category.application.service.processor.CategoryProcessor;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.item.SkuInternalItem;
import com.commercefoundry.domainlayer.product.adapter.in.internal.presenter.SkuInternalPresenter;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.ProductSkuItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.ProductListItemResponse;
import com.commercefoundry.domainlayer.product.adapter.in.web.presenter.ProductWebPresenter;
import com.commercefoundry.domainlayer.product.adapter.out.observation.PriceSourceMetricsAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.PriceSourceSnapshotRepositoryAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.ProductContentBlockRepositoryAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.ProductCustomOrderFieldRepositoryAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.ProductImageRepositoryAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.ProductOptionRepositoryAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.ProductRepositoryAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.SkuRepositoryAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.StockRepositoryAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.mapper.CurrencyPriceMapperImpl;
import com.commercefoundry.domainlayer.product.application.mapper.ProductCustomOrderFieldMapperImpl;
import com.commercefoundry.domainlayer.product.application.mapper.ProductImageMapperImpl;
import com.commercefoundry.domainlayer.product.application.mapper.ProductMapperImpl;
import com.commercefoundry.domainlayer.product.application.mapper.ProductOptionMapperImpl;
import com.commercefoundry.domainlayer.product.application.mapper.SkuMapperImpl;
import com.commercefoundry.domainlayer.product.application.mapper.StockMapperImpl;
import com.commercefoundry.domainlayer.product.application.model.ProductSortType;
import com.commercefoundry.domainlayer.product.application.port.in.ProductWebUseCase;
import com.commercefoundry.domainlayer.product.application.port.in.SkuInternalUseCase;
import com.commercefoundry.domainlayer.product.application.port.out.PriceSourceSnapshotRepositoryPort;
import com.commercefoundry.domainlayer.product.application.service.ProductWebFacade;
import com.commercefoundry.domainlayer.product.application.service.SkuInternalFacade;
import com.commercefoundry.domainlayer.product.application.service.processor.PriceSourceSnapshotResolver;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductListProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.SkuInternalProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.StoreCurrencyProcessor;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.domain.model.Sku;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.global.config.ProductServiceFeaturesConfig;
import com.commercefoundry.global.properties.PriceSourceProperties;
import com.commercefoundry.global.properties.StoreProperties;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.persistence.config.SnowflakeConfigurer;
import com.commercefoundry.persistence.config.SnowflakePropertiesConfig;
import com.commercefoundry.persistence.dto.SliceResponse;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.LongStream;
import javax.sql.DataSource;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@DataJpaTest(showSql = false, properties = {
    "spring.jpa.properties.hibernate.session_factory.statement_inspector=com.commercefoundry.PriceSourceSnapshotIntegrationTest$SqlProbe",
    "spring.datasource.url=jdbc:h2:mem:price-source-snapshot;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS product"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({ProductServiceFeaturesConfig.class, QuerydslConfigurer.class, PriceSourceSnapshotRepositoryAdapter.class,
    ProductMapperImpl.class, SkuMapperImpl.class, CurrencyPriceMapperImpl.class,
    // 고객 상품 상세 Facade 를 실제 트랜잭션 프록시로 부르는 데 필요한 빈 — 이 클래스 전용 컨텍스트(AFTER_CLASS)라 다른 시험과 공유하지 않는다
    ProductWebFacade.class, CategoryProcessor.class, ProductListProcessor.class, ProductDetailProcessor.class, StoreCurrencyProcessor.class, ProductWebPresenter.class,
    ProductRepositoryAdapter.class, ProductOptionRepositoryAdapter.class, SkuRepositoryAdapter.class, StockRepositoryAdapter.class,
    ProductImageRepositoryAdapter.class, ProductCustomOrderFieldRepositoryAdapter.class, ProductContentBlockRepositoryAdapter.class, CategoryRepositoryAdapter.class,
    ProductOptionMapperImpl.class, StockMapperImpl.class, ProductImageMapperImpl.class, ProductCustomOrderFieldMapperImpl.class, CategoryMapperImpl.class,
    SnowflakePropertiesConfig.class, SnowflakeConfigurer.class,
    // 서비스 간 SKU 조회 Facade(#20 B4b)와 지표 어댑터. 슬라이스에는 Micrometer 자동 구성이 없어 이 컨텍스트 전용 레지스트리를 둔다(기본 생성자)
    SkuInternalFacade.class, SkuInternalProcessor.class, SkuInternalPresenter.class, PriceSourceMetricsAdapter.class, SimpleMeterRegistry.class})
@EnableConfigurationProperties({StoreProperties.class, PriceSourceProperties.class})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PriceSourceSnapshotIntegrationTest {
    @Autowired PriceSourceSnapshotRepositoryPort port;
    @Autowired ProductWebUseCase productWebUseCase;
    @Autowired ProductListProcessor productListProcessor;
    @Autowired ProductDetailProcessor productDetailProcessor;
    @Autowired StoreCurrencyProcessor storeCurrencyProcessor;
    @Autowired SkuInternalUseCase skuInternalUseCase;
    @Autowired SkuInternalProcessor skuInternalProcessor;
    @Autowired MeterRegistry meterRegistry;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager manager;
    @Autowired EntityManager em;
    JdbcTemplate jdbc;
    static final String MARKER = "snapshot-fixture-marker";
    static final long CATEGORY_ID = 999;
    static final List<String> TABLES = List.of("sku_price", "product_price", "sku", "product_option_value", "product_option_group", "product", "category");

    public static class SqlProbe implements StatementInspector {
        static final ThreadLocal<List<String>> SQL = new ThreadLocal<>();
        static final ThreadLocal<Consumer<String>> BEFORE_EXECUTION = new ThreadLocal<>();

        static void beforeSecond(Runnable action) {
            BEFORE_EXECUTION.set(sql -> {
                if (SQL.get().size() == 2) {
                    action.run();
                }
            });
        }

        @Override public String inspect(String sql) {
            var seen = SQL.get();
            if (seen != null) {
                String statement = sql.stripLeading().toLowerCase(Locale.ROOT);
                seen.add(statement);
                var action = BEFORE_EXECUTION.get();
                if (action != null) {
                    action.accept(statement);
                }
            }
            return sql;
        }
    }

    @BeforeEach
    void prepare() {
        jdbc = new JdbcTemplate(dataSource);
    }

    @AfterEach
    void clean() {
        SqlProbe.SQL.remove();
        SqlProbe.BEFORE_EXECUTION.remove();
        // 재고 행은 명시 통화 시험(#20 C1)만 넣는다 — 기본 키가 sku_id 라 storedRows 대조 표(TABLES)에는 넣지 않는다
        jdbc.update("delete from product.stock");
        // 진열 카테고리는 명시 통화 목록 정렬 시험(#20 C2)만 넣는다
        jdbc.update("delete from product.product_category");
        TABLES.forEach(table -> jdbc.update("delete from product." + table));
    }

    @Test
    void fourQueriesRetainHiddenDeletedStoppedRetiredAndUnprojectedPrices() {
        product(2, "USD", true);
        product(1, "KRW", false);
        sku(20, 2, "USD", true);
        sku(10, 1, "KRW", false);
        jdbc.update("insert into product.product_option_value (id,product_id,option_group_id,name,display_order,retired_at,created_at,updated_at)"
            + " values (20,2,1,'retired',0,current_timestamp,current_timestamp,current_timestamp)");
        productPrice(100, 1, "USD", 8);
        productPrice(101, 2, "USD", 9);
        skuPrice(200, 20, "USD", 0);
        var before = storedRows();

        measure();
        var ids = new ArrayList<>(List.of(2L, 1L, 2L));
        var view = port.readByProductIds(ids);
        ids.clear();
        assertSelects(4);
        assertThat(view.products()).extracting(Product::id).containsExactly(1L, 2L);
        assertThat(view.products().get(1).deletedAt()).isNotNull();
        assertThat(view.products().getFirst().visible()).isFalse();
        assertThat(view.products()).extracting(Product::salePrice).containsExactly(Money.of(0, KRW), Money.of(0, USD));
        assertThat(view.products()).allMatch(product -> product.listPrice() == null);
        assertThat(view.skus()).extracting(Sku::id).containsExactly(10L, 20L);
        assertThat(view.skus().get(1).saleStatus()).isEqualTo(SaleStatus.STOP_SELLING);
        assertThat(view.productPrices()).extracting(row -> row.salePrice()).containsExactly(Money.of(8, USD), Money.of(9, USD));
        assertThat(view.skuPrices()).singleElement().satisfies(row -> assertThat(row.additionalPrice()).isEqualTo(Money.of(0, USD)));
        assertThat(view.toString()).doesNotContain(MARKER);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> view.skus().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(storedRows()).isEqualTo(before);
    }

    @Test
    void emptyMissingAndNoSkuStopAtTheRequiredQuery() {
        product(1, "KRW", false);
        measure();
        assertThat(port.readByProductIds(List.of()).products()).isEmpty();
        assertSelects(0);
        measure();
        PriceSourceSnapshotRepositoryAdapterTest.assertFailure(catchThrowable(() -> port.readByProductIds(List.of(1L, 2L))), PRODUCT_MISSING);
        assertSelects(1);
        measure();
        assertThat(port.readByProductIds(List.of(1L)).skuPrices()).isEmpty();
        assertSelects(3);
    }

    @Test
    void fiftyProductsAndTwoThousandSkusStayBoundedAndOverflowStopsBeforePriceQueries() {
        var ids = LongStream.rangeClosed(1, 50).boxed().toList();
        ids.forEach(id -> product(id, "KRW", false));
        var rows = LongStream.rangeClosed(1, 2000).mapToObj(id -> new Object[]{id, id % 50 + 1, Long.toString(id)}).toList();
        jdbc.batchUpdate("insert into product.sku (id,product_id,option_value_key,additional_price_amount,additional_price_currency,"
            + "sale_status,created_at,updated_at) values (?,?,?,0,'KRW','ON_SALE',current_timestamp,current_timestamp)", rows);
        measure();
        assertThat(port.readByProductIds(ids).skus()).hasSize(2000);
        assertSelects(4);
        assertThat(SqlProbe.SQL.get()).allMatch(sql -> sql.contains("fetch first") || sql.contains(" limit "));
        sku(2001, 1, "KRW", true);
        var before = storedRows();
        measure();
        PriceSourceSnapshotRepositoryAdapterTest.assertFailure(catchThrowable(() -> port.readByProductIds(ids)), ROW_LIMIT_EXCEEDED);
        assertSelects(2);
        assertThat(storedRows()).isEqualTo(before);
    }

    @Test
    void currentTransactionReadRejectsMissingOrDefaultIsolationCallerWithoutSql() {
        seedPricedProduct();
        measure();
        PriceSourceSnapshotRepositoryAdapterTest.assertFailure(
            catchThrowable(() -> port.readByProductIdsInCurrentTransaction(List.of(1L))), CALLER_TRANSACTION_REQUIRED);
        var readOnlyDefault = new TransactionTemplate(manager);
        readOnlyDefault.setReadOnly(true);
        readOnlyDefault.executeWithoutResult(status -> PriceSourceSnapshotRepositoryAdapterTest.assertFailure(
            catchThrowable(() -> port.readByProductIdsInCurrentTransaction(List.of(1L))), CALLER_TRANSACTION_REQUIRED));
        assertSelects(0);
    }

    /**
     * 상세 경로(D3) — 호출자가 상품을 먼저 읽은 read-only REPEATABLE_READ TX 안에서 snapshot 을 읽으면 호출자 커넥션 하나만 쓰고(새 커넥션 0),
     * 1차 캐시의 같은 상품 Entity 를 바꾸지 않은 채 resolve 까지 성공한다. 동시 커밋 시나리오는 PostgreSQL 하위 클래스에만 있다(H2 는 표마다 snapshot).
     */
    @Test
    void currentTransactionReadUsesOnlyTheCallerConnection() throws Exception {
        seedPricedProduct();
        var pool = dataSource.unwrap(com.zaxxer.hikari.HikariDataSource.class).getHikariPoolMXBean();
        int[] activeDuringSnapshot = {-1};
        callerTemplate().executeWithoutResult(status -> {
            var caller = em.find(ProductEntity.class, 1L);
            measure();
            SqlProbe.beforeSecond(() -> activeDuringSnapshot[0] = pool.getActiveConnections());
            try {
                var projection = PriceSourceSnapshotResolver.resolve(port.readByProductIdsInCurrentTransaction(List.of(1L))).getFirst();
                assertSelects(4);
                assertThat(projection.product().salePrice()).isEqualTo(Money.of(1_000, KRW));
                assertThat(projection.skus()).singleElement().satisfies(sku -> assertThat(sku.additionalPrice()).isEqualTo(Money.zero(KRW)));
                assertThat(em.contains(caller)).isTrue();
            } finally {
                SqlProbe.BEFORE_EXECUTION.remove();
            }
        });
        assertThat(activeDuringSnapshot[0]).as("호출자 커넥션 하나만 빌린다").isEqualTo(1);
    }

    /** 공개 목록·상세의 언어를 바꿔도 추가 통화 가격행이 기준통화의 최소 단위 금액을 바꾸지 않는다. */
    @ParameterizedTest
    @EnumSource(value = CurrencyCode.class, names = {"KRW", "USD"})
    void publicCatalogKeepsTheSameBaseCurrencyInBothLanguages(CurrencyCode currency) {
        CurrencyCode additional = currency == KRW ? USD : KRW;
        long baseAmount = currency == KRW ? 39_000 : 1_237;
        long surcharge = currency == KRW ? 500 : 19;
        long additionalAmount = currency == KRW ? 2_501 : 90_123;
        seedVisibleProduct(1);
        jdbc.update("update product.product set sale_price_amount=?, sale_price_currency=?, name_en=? where id=?",
            baseAmount, currency.name(), "Synthetic product", 1);
        sku(10, 1, currency.name(), false);
        sku(11, 1, currency.name(), false);
        jdbc.update("update product.sku set additional_price_amount=? where id=?", surcharge, 11);
        productPrice(100, 1, currency.name(), baseAmount);
        productPrice(101, 1, additional.name(), additionalAmount);
        skuPrice(200, 10, currency.name(), 0);
        skuPrice(201, 11, currency.name(), surcharge);
        skuPrice(202, 10, additional.name(), 0);

        var previous = LocaleContextHolder.getLocaleContext();
        var basePrice = new MoneyItem(baseAmount, currency.name());
        try {
            for (Locale locale : List.of(Locale.KOREAN, Locale.US)) {
                LocaleContextHolder.setLocale(locale);
                String name = locale.equals(Locale.US) ? "Synthetic product" : MARKER;
                var list = productWebUseCase.searchProducts(null, null, ProductSortType.NEWEST, 0, 20);
                var detail = productWebUseCase.getProduct(1L);

                assertThat(list.contents()).singleElement().satisfies(item -> {
                    assertThat(item.productId()).isEqualTo(detail.productId());
                    assertThat(item.name()).isEqualTo(name);
                    assertThat(item.salePrice()).isEqualTo(basePrice);
                });
                assertThat(detail.name()).isEqualTo(name);
                assertThat(detail.salePrice()).isEqualTo(basePrice);
                assertThat(detail.skus()).extracting(ProductSkuItem::skuId, ProductSkuItem::additionalPrice, ProductSkuItem::salePrice)
                    .containsExactlyInAnyOrder(
                        tuple("10", new MoneyItem(0, currency.name()), basePrice),
                        tuple("11", new MoneyItem(surcharge, currency.name()), new MoneyItem(baseAmount + surcharge, currency.name())));
            }
        } finally {
            LocaleContextHolder.setLocaleContext(previous);
        }
    }

    /**
     * B4 생산 경로 — 실제 {@link ProductWebUseCase} 프록시가 연 TX 안에서 PRICE_BOOK 상세가 참여 snapshot 을 읽어 투영 가격으로 응답한다.
     * 예외 없이 끝나는 것 자체가 {@code getProduct} 의 TX 속성(read-only · REPEATABLE_READ)이 어댑터 사전조건을 만족한다는 증명이다 —
     * 누가 격리 수준을 지우거나 다른 TX 안에서 부르게 바꾸면 {@code CALLER_TRANSACTION_REQUIRED} 로 여기서 깨진다.
     */
    @Test
    void priceBookDetailThroughTheFacadeProxyRespondsWithProjectedPrices() {
        seedVisibleProduct(1);
        sku(10, 1, "KRW", false);
        sku(11, 1, "KRW", false);
        jdbc.update("update product.sku set additional_price_amount=500 where id=10");
        productPrice(100, 1, "KRW", 1_000);
        skuPrice(200, 10, "KRW", 500);
        skuPrice(201, 11, "KRW", 0);

        var response = inPriceBookMode(() -> productWebUseCase.getProduct(1L));

        assertThat(response.productId()).isEqualTo("1");
        assertThat(response.categoryPath()).hasSize(1);
        assertThat(response.salePrice()).isEqualTo(new MoneyItem(1_000, "KRW"));
        assertThat(response.skus()).extracting(ProductSkuItem::skuId, ProductSkuItem::additionalPrice, ProductSkuItem::salePrice)
            .containsExactlyInAnyOrder(
                tuple("10", new MoneyItem(500, "KRW"), new MoneyItem(1_500, "KRW")),
                tuple("11", new MoneyItem(0, "KRW"), new MoneyItem(1_000, "KRW")));
    }

    /** 같은 경로에서 기준통화 가격행이 없으면 고정 메시지 · cause 없는 내부 오류다 — 메시지에 ID · 금액이 없다(#20 D7). */
    @Test
    void priceBookDetailThroughTheFacadeProxyFailsSanitizedWhenThePriceRowIsMissing() {
        seedVisibleProduct(2);
        sku(20, 2, "KRW", false);

        Throwable failure = catchThrowable(() -> inPriceBookMode(() -> productWebUseCase.getProduct(2L)));

        assertThat(failure).isExactlyInstanceOf(IllegalStateException.class).hasNoCause();
        assertThat(failure.getMessage()).isNotBlank().doesNotContainPattern("\\d");
    }

    @ParameterizedTest
    @EnumSource(value = CurrencyCode.class, names = {"KRW", "USD"})
    void priceBookReadsDoNotSubstituteAnAdditionalCurrencyForAMissingBaseSkuPrice(CurrencyCode baseCurrency) {
        CurrencyCode additionalCurrency = baseCurrency == KRW ? USD : KRW;
        long baseAmount = baseCurrency == KRW ? 39_000 : 1_237;
        long additionalAmount = baseCurrency == KRW ? 1_237 : 39_000;
        var basePrice = new MoneyItem(baseAmount, baseCurrency.name());
        seedVisibleProduct(2);
        jdbc.update("update product.product set sale_price_amount=?, sale_price_currency=? where id=2", baseAmount, baseCurrency.name());
        sku(20, 2, baseCurrency.name(), false);
        productPrice(100, 2, baseCurrency.name(), baseAmount);
        productPrice(101, 2, additionalCurrency.name(), additionalAmount);
        skuPrice(200, 20, additionalCurrency.name(), 0);
        var storedBefore = storedRows();

        assertThat(productWebUseCase.getProduct(2L).skus()).singleElement()
            .satisfies(sku -> assertThat(sku.salePrice()).isEqualTo(basePrice));
        Throwable failure = catchThrowable(() -> inPriceBookMode(() -> productWebUseCase.getProduct(2L)));

        assertThat(failure).isExactlyInstanceOf(IllegalStateException.class).hasNoCause();
        assertThat(failure.getMessage()).isEqualTo("상품 상세 가격 원천을 사용할 수 없습니다");
        var incomplete = inPriceBookMode(skuInternalProcessor, () -> skuInternalUseCase.getSkus(List.of(20L)));
        assertThat(incomplete.skus()).isEmpty();
        assertThat(storedRows()).isEqualTo(storedBefore);

        skuPrice(201, 20, baseCurrency.name(), 0);
        var restored = inPriceBookMode(() -> productWebUseCase.getProduct(2L));
        assertThat(restored.skus()).singleElement()
            .satisfies(sku -> assertThat(sku.salePrice()).isEqualTo(basePrice));
        var complete = inPriceBookMode(skuInternalProcessor, () -> skuInternalUseCase.getSkus(List.of(20L)));
        assertThat(complete.skus()).extracting(SkuInternalItem::skuId, SkuInternalItem::salePrice)
            .containsExactly(tuple("20", basePrice));
    }

    /**
     * B4b 생산 경로 — 실제 {@link SkuInternalUseCase} 프록시(read-only · REPEATABLE_READ)가 연 TX 안에서 PRICE_BOOK 서비스 간 SKU 조회가 참여 snapshot 을 읽는다.
     * drift 상품의 SKU 만 응답에서 빠지고(D8) 나머지는 요청 순서 · 투영 가격 그대로이며, 뺀 상품은 사유 태그 카운터에 한 번 잡힌다.
     * 예외 없이 끝나는 것이 {@code getSkus} 의 TX 속성이 어댑터의 참여 사전조건을 만족한다는 증명이다.
     */
    @Test
    void priceBookInternalSkusThroughTheFacadeProxyExcludeOnlyTheDriftedProduct() {
        seedVisibleProduct(1);
        sku(10, 1, "KRW", false);
        sku(11, 1, "KRW", false);
        jdbc.update("update product.sku set additional_price_amount=500 where id=10");
        productPrice(100, 1, "KRW", 1_000);
        skuPrice(200, 10, "KRW", 500);
        skuPrice(201, 11, "KRW", 0);
        // 상품 2 는 legacy 판매가(1,000)와 가격행(1,001)이 어긋난다
        seedVisibleProduct(2);
        sku(20, 2, "KRW", false);
        productPrice(101, 2, "KRW", 1_001);
        skuPrice(202, 20, "KRW", 0);
        double driftBefore = excludedProducts("LEGACY_DRIFT");

        var response = inPriceBookMode(skuInternalProcessor, () -> skuInternalUseCase.getSkus(List.of(20L, 10L, 11L)));

        assertThat(response.skus()).extracting(SkuInternalItem::skuId, SkuInternalItem::salePrice, SkuInternalItem::additionalPrice).containsExactly(
            tuple("10", new MoneyItem(1_500, "KRW"), new MoneyItem(500, "KRW")),
            tuple("11", new MoneyItem(1_000, "KRW"), new MoneyItem(0, "KRW")));
        assertThat(excludedProducts("LEGACY_DRIFT") - driftBefore).isEqualTo(1.0);
    }

    /**
     * #20 C1 명시 통화 상세 — KRW 기준 상품 1(1,000 · SKU 10 추가금 0 · SKU 11 추가금 500)에 USD 가격행(상품 1,237, SKU 10 만 0)이 있다.
     * 모드(LEGACY · PRICE_BOOK)와 상관없이 실제 Facade 프록시 TX 에 참여한 snapshot 으로 USD 가격을 내고, USD 로 팔지 않는 SKU 11 만 가격 null 이다.
     * 기준통화(KRW) 명시는 미지정과 값이 같고 soldInCurrency 만 true 다. 미지정 응답에는 soldInCurrency 가 없다. 서비스 간 SKU 응답(order 주문 금액 원천)은 KRW 그대로다.
     */
    @ParameterizedTest
    @EnumSource(PriceSourceProperties.Mode.class)
    void explicitCurrencyDetailUsesTheCurrencyRowsAndLeavesInternalSkusUnchanged(PriceSourceProperties.Mode mode) {
        seedUsdPricedProduct();
        var storedBefore = storedRows();

        var unspecified = inMode(mode, () -> productWebUseCase.getProduct(1L));
        var usd = inMode(mode, () -> withSelectableCurrencies(() -> productWebUseCase.getProduct(1L, "USD")));
        var krw = inMode(mode, () -> withSelectableCurrencies(() -> productWebUseCase.getProduct(1L, "KRW")));

        assertThat(usd.salePrice()).isEqualTo(new MoneyItem(1_237, "USD"));
        assertThat(usd.listPrice()).isNull();
        assertThat(usd.discountRate()).isNull();
        assertThat(usd.saleStatus().code()).isEqualTo("ON_SALE");
        assertThat(usd.skus()).extracting(ProductSkuItem::skuId, ProductSkuItem::additionalPrice, ProductSkuItem::salePrice, ProductSkuItem::soldInCurrency)
            .containsExactly(tuple("10", new MoneyItem(0, "USD"), new MoneyItem(1_237, "USD"), true), tuple("11", null, null, false));
        assertThat(usd.skus()).extracting(sku -> sku.saleStatus().code()).as("판매 상태는 실제 값 — 미지원을 품절로 바꾸지 않는다")
            .containsExactlyElementsOf(unspecified.skus().stream().map(sku -> sku.saleStatus().code()).toList());

        assertThat(unspecified.salePrice()).isEqualTo(new MoneyItem(1_000, "KRW"));
        assertThat(unspecified.skus()).extracting(ProductSkuItem::soldInCurrency).containsOnlyNulls();
        assertThat(krw.skus()).extracting(ProductSkuItem::soldInCurrency).containsOnly(true);
        assertThat(krw).usingRecursiveComparison().ignoringFields("skus").isEqualTo(unspecified);
        assertThat(krw.skus()).usingRecursiveFieldByFieldElementComparatorIgnoringFields("soldInCurrency").containsExactlyElementsOf(unspecified.skus());

        var internal = inPriceBookOrLegacy(mode, () -> skuInternalUseCase.getSkus(List.of(10L, 11L)));
        assertThat(internal.skus()).extracting(SkuInternalItem::skuId, SkuInternalItem::salePrice, SkuInternalItem::additionalPrice).containsExactly(
            tuple("10", new MoneyItem(1_000, "KRW"), new MoneyItem(0, "KRW")),
            tuple("11", new MoneyItem(1_500, "KRW"), new MoneyItem(500, "KRW")));
        assertThat(storedRows()).isEqualTo(storedBefore);
    }

    /**
     * 그 통화 가격행이 없는 상품은 404 {@code PRODUCT_001} 이다 — 기준통화 가격행조차 없는 이행 전(backfill 전) LEGACY 상품도 500 이 아니다.
     * 선택 통화 목록이 비면(기본 = 꺼짐) 가격행이 있어도 400 {@code PRODUCT_009} 다.
     */
    @ParameterizedTest
    @EnumSource(PriceSourceProperties.Mode.class)
    void explicitCurrencyWithoutACurrencyRowIsNotFoundAndAnEmptyListIsUnsupported(PriceSourceProperties.Mode mode) {
        seedUsdPricedProduct();
        seedVisibleProduct(2);
        sku(20, 2, "KRW", false);
        productPrice(110, 2, "KRW", 1_000);
        skuPrice(220, 20, "KRW", 0);
        seedVisibleProduct(3);
        sku(30, 3, "KRW", false);

        for (long productId : mode == PriceSourceProperties.Mode.LEGACY ? new long[]{2L, 3L} : new long[]{2L}) {
            Throwable notFound = catchThrowable(() -> inMode(mode, () -> withSelectableCurrencies(() -> productWebUseCase.getProduct(productId, "USD"))));
            assertThat(notFound).as("상품 %d", productId).isInstanceOf(ProductException.class);
            assertThat(((ProductException) notFound).getErrorCode()).isEqualTo(ProductErrorCode.NOT_FOUND_PRODUCT);
        }
        Throwable disabled = catchThrowable(() -> inMode(mode, () -> productWebUseCase.getProduct(1L, "USD")));
        assertThat(disabled).isInstanceOf(ProductException.class);
        assertThat(((ProductException) disabled).getErrorCode()).isEqualTo(ProductErrorCode.CURRENCY_UNSUPPORTED);
    }

    /**
     * 역방향 — USD 기준 상품(USD 1,237 · SKU 40)을 {@code ?currency=KRW} 로 보면 KRW 행(1,500)으로 내고, 기준통화(USD) 명시는 미지정과 값이 같다.
     * 두 모드 같다. 서비스 간 SKU 응답은 기준통화(USD) 그대로다.
     */
    @ParameterizedTest
    @EnumSource(PriceSourceProperties.Mode.class)
    void usdBaseProductWithExplicitKrwUsesTheKrwRows(PriceSourceProperties.Mode mode) {
        seedVisibleProduct(4);
        jdbc.update("update product.product set sale_price_currency='USD', sale_price_amount=1237 where id=4");
        sku(40, 4, "USD", false);
        jdbc.update("insert into product.stock (sku_id,available_quantity,stock_managed,created_at,updated_at) values (40,5,true,current_timestamp,current_timestamp)");
        productPrice(400, 4, "USD", 1_237);
        skuPrice(410, 40, "USD", 0);
        productPrice(401, 4, "KRW", 1_500);
        skuPrice(411, 40, "KRW", 0);

        var unspecified = inMode(mode, () -> productWebUseCase.getProduct(4L));
        var krw = inMode(mode, () -> withSelectableCurrencies(() -> productWebUseCase.getProduct(4L, "KRW")));
        var usd = inMode(mode, () -> withSelectableCurrencies(() -> productWebUseCase.getProduct(4L, "USD")));

        assertThat(unspecified.salePrice()).isEqualTo(new MoneyItem(1_237, "USD"));
        assertThat(krw.salePrice()).isEqualTo(new MoneyItem(1_500, "KRW"));
        assertThat(krw.saleStatus().code()).isEqualTo("ON_SALE");
        assertThat(krw.skus()).extracting(ProductSkuItem::skuId, ProductSkuItem::additionalPrice, ProductSkuItem::salePrice, ProductSkuItem::soldInCurrency)
            .containsExactly(tuple("40", new MoneyItem(0, "KRW"), new MoneyItem(1_500, "KRW"), true));
        assertThat(usd).usingRecursiveComparison().ignoringFields("skus").isEqualTo(unspecified);
        assertThat(usd.skus()).usingRecursiveFieldByFieldElementComparatorIgnoringFields("soldInCurrency").containsExactlyElementsOf(unspecified.skus());

        var internal = inPriceBookOrLegacy(mode, () -> skuInternalUseCase.getSkus(List.of(40L)));
        assertThat(internal.skus()).extracting(SkuInternalItem::skuId, SkuInternalItem::salePrice).containsExactly(tuple("40", new MoneyItem(1_237, "USD")));
    }

    /**
     * #20 C2a 대조 행렬 — 사례마다 "USD(또는 KRW) 명시 목록에 있다 ⇔ 같은 통화 상세가 404 가 아니다" 를 실제 상세 Facade 로 단언한다.
     * 목록은 SQL 한 문장, 상세는 PriceBook 이라 두 구현이 갈라지면 여기서 깨진다. 두 모드 모두 같은 목록이고, 목록 카드와 상세 상단 값(판매가 · 정가 · 할인율 · 판매 상태)이 같다.
     * 카드의 {@code hasOptionSurcharge} 는 상세 SKU 중 그 통화로 파는 판매중 SKU 의 추가금 최소 ≠ 최대와 같다. 전시 · 룩이 쓸 카드 조회({@code summarizeVisible})도 같은 상품만 낸다.
     * PRICE_BOOK 에서 가격행이 어긋난 상품(12 의 KRW · 18 의 KRW)은 상세가 500 이다 — 404 가 아니므로 목록에 있는 것과 맞다(D9 한계).
     */
    @ParameterizedTest
    @EnumSource(PriceSourceProperties.Mode.class)
    void explicitCurrencyListMatchesTheSameCurrencyDetailNotFoundRule(PriceSourceProperties.Mode mode) {
        seedCurrencyMatrix();
        var storedBefore = storedRows();
        var surchargeSeen = new java.util.HashSet<Boolean>();

        for (CurrencyCode currency : List.of(USD, KRW)) {
            var list = inMode(mode, () -> withSelectableCurrencies(() -> productWebUseCase.searchProducts(null, null, ProductSortType.NEWEST, 0, 100, currency.name())));
            var listed = list.contents().stream().collect(java.util.stream.Collectors.toMap(item -> Long.parseLong(item.productId()), item -> item));
            assertThat(list.hasNext()).isFalse();
            assertThat(listed.keySet()).as("%s 목록", currency).containsExactlyInAnyOrderElementsOf(MatrixCase.listedIn(currency));
            List<Long> allIds = java.util.Arrays.stream(MatrixCase.values()).map(matrixCase -> matrixCase.productId).toList();
            assertThat(productListProcessor.summarizeVisible(allIds, Locale.KOREAN, currency).keySet()).as("%s 카드 조회(전시 · 룩)", currency)
                .isEqualTo(listed.keySet());
            for (MatrixCase matrixCase : MatrixCase.values()) {
                Throwable failure = catchThrowable(() -> inMode(mode, () -> withSelectableCurrencies(() -> productWebUseCase.getProduct(matrixCase.productId, currency.name()))));
                boolean notFound = failure instanceof ProductException exception && exception.getErrorCode() == ProductErrorCode.NOT_FOUND_PRODUCT;
                assertThat(listed.containsKey(matrixCase.productId)).as("%s %s — 목록에 있다 ⇔ 상세가 404 가 아니다(%s)", currency, matrixCase, failure)
                    .isEqualTo(!notFound);
                if (failure == null) {
                    var detail = inMode(mode, () -> withSelectableCurrencies(() -> productWebUseCase.getProduct(matrixCase.productId, currency.name())));
                    var card = listed.get(matrixCase.productId);
                    assertThat(card.salePrice()).as("%s %s 판매가", currency, matrixCase).isEqualTo(detail.salePrice());
                    assertThat(card.listPrice()).as("%s %s 정가", currency, matrixCase).isEqualTo(detail.listPrice());
                    assertThat(card.discountRate()).as("%s %s 할인율", currency, matrixCase).isEqualTo(detail.discountRate());
                    assertThat(card.saleStatus().code()).as("%s %s 판매 상태", currency, matrixCase).isEqualTo(detail.saleStatus().code());
                    // 판매중 SKU = SKU 판매 상태 ON_SALE — 상세 코드로는 ON_SALE · SOLD_OUT(품절도 판매중 SKU 다). 판매 종료 상품(9)은 SKU 가 하나라 어느 쪽도 차이가 없다
                    List<Long> soldOnSale = detail.skus().stream()
                        .filter(sku -> Boolean.TRUE.equals(sku.soldInCurrency()) && !"STOP_SELLING".equals(sku.saleStatus().code()))
                        .map(sku -> sku.additionalPrice().amount())
                        .toList();
                    boolean surcharge = !soldOnSale.isEmpty() && !java.util.Collections.min(soldOnSale).equals(java.util.Collections.max(soldOnSale));
                    assertThat(card.hasOptionSurcharge()).as("%s %s 옵션 추가금 차이 — 그 통화로 파는 판매중 SKU 의 추가금 최소 ≠ 최대", currency, matrixCase)
                        .isEqualTo(surcharge);
                    surchargeSeen.add(surcharge);
                }
            }
        }
        assertThat(surchargeSeen).as("행렬에 추가금 차이가 있는 사례(2 USD 0 · 40)와 없는 사례가 함께 있다").containsExactlyInAnyOrder(true, false);

        var usd = withSelectableCurrencies(() -> productWebUseCase.searchProducts(null, null, ProductSortType.NEWEST, 0, 100, "USD")).contents().stream()
            .collect(java.util.stream.Collectors.toMap(ProductListItemResponse::productId, item -> item));
        assertThat(usd.get("2").salePrice()).isEqualTo(new MoneyItem(1_237, "USD"));
        assertThat(usd.get("2").listPrice()).isEqualTo(new MoneyItem(1_500, "USD"));
        assertThat(usd.get("2").discountRate()).isEqualTo(17);
        assertThat(usd.get("7").saleStatus().code()).isEqualTo("STOP_SELLING");
        assertThat(usd.get("8").saleStatus().code()).isEqualTo("SOLD_OUT");
        assertThat(usd.get("9").saleStatus().code()).isEqualTo("STOP_SELLING");
        assertThat(usd.get("13").salePrice()).as("USD 기준 상품의 USD 는 legacy").isEqualTo(new MoneyItem(1_237, "USD"));
        assertThat(withSelectableCurrencies(() -> productWebUseCase.searchProducts(null, null, ProductSortType.NEWEST, 0, 100, "KRW")).contents())
            .filteredOn(item -> item.productId().equals("13")).singleElement()
            .satisfies(item -> assertThat(item.salePrice()).isEqualTo(new MoneyItem(1_500, "KRW")));
        assertThat(storedRows()).isEqualTo(storedBefore);
    }

    /** 대조 행렬 사례 — 상품 아이디와 USD · KRW 명시 목록에 있어야 하는가. 이름은 사례 설명이다. */
    enum MatrixCase {
        NO_CURRENCY_ROW(1, false, true),
        ALL_SKUS_SUPPORTED(2, true, true),
        SOME_SKUS_SUPPORTED(3, true, true),
        PRODUCT_ROW_WITHOUT_SKU_ROWS(4, false, true),
        ONLY_RETIRED_VALUE_SKU_SUPPORTED(5, false, true),
        ONLY_RETIRED_GROUP_SKU_SUPPORTED(6, false, true),
        RETIRED_AND_STOPPED_SKU_SUPPORTED(7, true, true),
        SUPPORTED_SKUS_SOLD_OUT(8, true, true),
        PRODUCT_STOPPED(9, true, true),
        HIDDEN(10, false, false),
        DELETED(11, false, false),
        SKU_ROW_WITHOUT_PRODUCT_ROW(12, false, true),
        USD_BASE_WITH_KRW_ROWS(13, true, true),
        USD_BASE_WITHOUT_KRW_ROWS(14, true, false),
        NO_OPTIONS(15, true, true),
        RETIRED_VALUE_1_KEY_11(16, true, true),
        RETIRED_VALUE_2_KEY_2_22(17, false, true),
        BEFORE_BACKFILL(18, false, true),
        RETIRED_LAST_TOKEN_KEY_190_199(19, false, true),
        RETIRED_MIDDLE_TOKEN_KEY_200_205_209(20, false, true),
        OTHER_PRODUCTS_RETIRED_VALUE_IN_KEY(21, true, true);

        final long productId;
        final boolean usd;
        final boolean krw;

        MatrixCase(long productId, boolean usd, boolean krw) {
            this.productId = productId;
            this.usd = usd;
            this.krw = krw;
        }

        static List<Long> listedIn(CurrencyCode currency) {
            return java.util.Arrays.stream(values()).filter(value -> currency == USD ? value.usd : value.krw).map(value -> value.productId).toList();
        }
    }

    /** {@link MatrixCase} 의 데이터. KRW 기준 상품은 기준통화 가격행이 완비라 PRICE_BOOK 상세도 정상이다(12 · 18 제외). 은퇴 SKU 는 판매 종료다. */
    void seedCurrencyMatrix() {
        krwProduct(1, 11);
        krwProduct(2, 21, 22);
        surcharge(22, 500);
        usdProduct(2, 1_237);
        jdbc.update("update product.product_price set list_price_amount=1500, list_price_currency='USD' where product_id=2 and sale_price_currency='USD'");
        usdSku(21, 0);
        usdSku(22, 40);
        krwProduct(3, 31, 32, 33, 34);
        surcharge(32, 500);
        surcharge(33, 900);
        surcharge(34, 5_000);
        usdProduct(3, 1_237);
        usdSku(32, 0);
        usdSku(33, 0);
        krwProduct(4, 41);
        usdProduct(4, 1_237);
        krwProduct(5, 51, 52);
        option(5, 51, true, false);
        option(5, 52, false, false);
        stopSku(51);
        usdProduct(5, 1_237);
        usdSku(51, 0);
        krwProduct(6, 61, 62);
        option(6, 61, false, true);
        option(6, 62, false, false);
        stopSku(61);
        usdProduct(6, 1_237);
        usdSku(61, 0);
        krwProduct(7, 71, 72, 73);
        option(7, 71, true, false);
        option(7, 72, false, false);
        option(7, 73, false, false);
        stopSku(71);
        stopSku(72);
        usdProduct(7, 1_237);
        usdSku(71, 0);
        usdSku(72, 0);
        krwProduct(8, 81, 82);
        jdbc.update("update product.stock set available_quantity=0 where sku_id=81");
        usdProduct(8, 1_237);
        usdSku(81, 0);
        krwProduct(9, 91);
        jdbc.update("update product.product set sale_status='STOP_SELLING' where id=9");
        usdProduct(9, 1_237);
        usdSku(91, 0);
        krwProduct(10, 101);
        jdbc.update("update product.product set visible=false where id=10");
        usdProduct(10, 1_237);
        usdSku(101, 0);
        krwProduct(11, 111);
        jdbc.update("update product.product set visible=false, sale_status='STOP_SELLING', deleted_at=current_timestamp where id=11");
        usdProduct(11, 1_237);
        usdSku(111, 0);
        krwProduct(12, 121);
        usdSku(121, 0);
        usdBaseProduct(13, 1_237, 131);
        productPrice(1_130, 13, "KRW", 1_500);
        skuPrice(11_310, 131, "KRW", 0);
        usdBaseProduct(14, 2_000, 141);
        krwProduct(15, 151);
        jdbc.update("update product.sku set option_value_key='' where id=151");
        usdProduct(15, 1_237);
        usdSku(151, 0);
        krwProduct(16, 161);
        option(16, 1, true, false);
        option(16, 11, false, false);
        jdbc.update("update product.sku set option_value_key='11' where id=161");
        usdProduct(16, 1_237);
        usdSku(161, 0);
        krwProduct(17, 171, 172);
        option(17, 2, true, false);
        option(17, 22, false, false);
        option(17, 172, false, false);
        jdbc.update("update product.sku set option_value_key='2,22' where id=171");
        stopSku(171);
        usdProduct(17, 1_237);
        usdSku(171, 0);
        seedVisibleProduct(18);
        sku(181, 18, "KRW", false);
        stock(181, 5);
        // 키는 값 아이디 오름차순이다 — 은퇴 토큰이 맨 끝(199) · 가운데(205)여도 은퇴 SKU 다
        krwProduct(19, 191, 192);
        option(19, 190, false, false);
        option(19, 199, true, false);
        option(19, 192, false, false);
        jdbc.update("update product.sku set option_value_key='190,199' where id=191");
        stopSku(191);
        usdProduct(19, 1_237);
        usdSku(191, 0);
        krwProduct(20, 201, 202);
        option(20, 200, false, false);
        option(20, 205, true, false);
        option(20, 209, false, false);
        option(20, 202, false, false);
        jdbc.update("update product.sku set option_value_key='200,205,209' where id=201");
        stopSku(201);
        usdProduct(20, 1_237);
        usdSku(201, 0);
        // 값 아이디는 전역 PK 다 — 키가 다른 상품(17)의 은퇴 값 2 를 가리켜도(데이터 오류) 이 상품의 은퇴 값이 아니라 SKU 는 보인다. 상세도 그 SKU 를 남긴다
        krwProduct(21, 211);
        jdbc.update("update product.sku set option_value_key='2' where id=211");
        usdProduct(21, 1_237);
        usdSku(211, 0);
    }

    /** offset 전에 거른다 — 5개 중 USD 로 파는 1 · 3 · 5 만 세서 size=2 면 첫 페이지 2개 + hasNext, 다음 페이지 1개다. */
    @Test
    void explicitCurrencyListFiltersBeforeTheOffset() {
        for (long id = 1; id <= 5; id++) {
            krwProduct(id, id * 10);
            if (id % 2 == 1) {
                usdProduct(id, 1_000 + id);
                usdSku(id * 10, 0);
            }
        }

        var first = withSelectableCurrencies(() -> productWebUseCase.searchProducts(null, null, ProductSortType.NEWEST, 0, 2, "USD"));
        var second = withSelectableCurrencies(() -> productWebUseCase.searchProducts(null, null, ProductSortType.NEWEST, 1, 2, "USD"));

        assertThat(first.contents()).extracting(ProductListItemResponse::productId).containsExactly("5", "3");
        assertThat(first.hasNext()).isTrue();
        assertThat(second.contents()).extracting(ProductListItemResponse::productId).containsExactly("1");
        assertThat(second.hasNext()).isFalse();
    }

    /**
     * 명시 통화 가격순은 그 통화 기본 판매가 · 동률은 최신순이다. KRW · USD 금액 순서가 다른 fixture 라 미지정(원시 금액) · KRW · USD 순서가 모두 다르다.
     * 검색어 · 카테고리 조건과 함께 써도 같은 규칙이다.
     */
    @Test
    void explicitCurrencyListSortsByThatCurrencyBasePrice() {
        long[][] krwAndUsd = {{1, 1_000, 900}, {2, 2_000, 700}, {3, 3_000, 900}, {4, 500, 1_500}};
        for (long[] row : krwAndUsd) {
            krwProduct(row[0], row[0] * 10);
            jdbc.update("update product.product set sale_price_amount=?, name=? where id=?", row[1], row[0] == 4 ? "silk" : "linen " + row[0], row[0]);
            usdProduct(row[0], row[2]);
            usdSku(row[0] * 10, 0);
        }
        usdBaseProduct(5, 800, 50);
        jdbc.update("insert into product.category (id,parent_id,name,display_order,visible,created_at,updated_at)"
            + " values (998,?,'child-category',0,true,current_timestamp,current_timestamp)", CATEGORY_ID);
        jdbc.update("insert into product.product_category (id,product_id,category_id,display_order,created_at,updated_at) values"
            + " (1,1,998,0,current_timestamp,current_timestamp),(3,3,998,0,current_timestamp,current_timestamp),(4,4,998,0,current_timestamp,current_timestamp)");

        assertThat(ids(null, null, ProductSortType.PRICE_ASC, "USD")).containsExactly("2", "5", "3", "1", "4");
        assertThat(ids(null, null, ProductSortType.PRICE_DESC, "USD")).containsExactly("4", "3", "1", "5", "2");
        assertThat(ids(null, null, ProductSortType.PRICE_ASC, "KRW")).containsExactly("4", "1", "2", "3");
        assertThat(ids(null, null, ProductSortType.PRICE_ASC, null)).as("미지정은 지금 그대로 원시 금액 순").containsExactly("4", "5", "1", "2", "3");
        assertThat(ids("LINEN", CATEGORY_ID, ProductSortType.PRICE_ASC, "USD")).as("검색어 · 상위 카테고리(하위 포함) 조합, 동률 최신순").containsExactly("3", "1");
        assertThat(ids("linen", CATEGORY_ID, ProductSortType.PRICE_DESC, "KRW")).containsExactly("3", "1");
        assertThat(withSelectableCurrencies(() -> productWebUseCase.searchProducts(null, null, ProductSortType.PRICE_ASC, 0, 20, "USD")).contents())
            .extracting(ProductListItemResponse::salePrice)
            .containsExactly(new MoneyItem(700, "USD"), new MoneyItem(800, "USD"), new MoneyItem(900, "USD"), new MoneyItem(900, "USD"), new MoneyItem(1_500, "USD"));
    }

    /**
     * 페이지당 쿼리 4(상품 행 · SKU 집계 · 대표 이미지 · 정지 이미지)는 상품 20개여도 같다. 두 모드 결과가 같고 가격 원천 snapshot 을 읽지 않는다.
     * 미지정 요청의 SQL 은 product_price · sku_price 를 건드리지 않는다.
     */
    @Test
    void explicitCurrencyListUsesFourQueriesInBothModesAndUnspecifiedNeverReadsPriceRows() {
        for (long id = 1; id <= 20; id++) {
            krwProduct(id, id * 10);
            usdProduct(id, 1_000 + id);
            usdSku(id * 10, 0);
        }

        measure();
        // PRICE_BOOK 쪽(inPriceBookMode)과 같은 한국어로 읽는다 — 판매 상태 이름이 언어를 따른다
        LocaleContextHolder.setLocale(Locale.KOREAN);
        SliceResponse<ProductListItemResponse> legacy;
        try {
            legacy = withSelectableCurrencies(() -> productWebUseCase.searchProducts(null, null, ProductSortType.PRICE_DESC, 0, 20, "USD"));
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
        assertSelects(4);
        assertThat(SqlProbe.SQL.get().get(0)).as("상품 행 — 가격행 left join 과 SKU 가격행 · 은퇴 옵션 EXISTS").contains("product_price", "sku_price", "product_option_value");
        assertThat(SqlProbe.SQL.get().get(1)).contains("sku_price").doesNotContain("product_price");
        assertThat(SqlProbe.SQL.get().subList(2, 4)).allMatch(sql -> sql.contains("product_image"));

        measure();
        var priceBook = inPriceBookMode(() -> withSelectableCurrencies(
            () -> productWebUseCase.searchProducts(null, null, ProductSortType.PRICE_DESC, 0, 20, "USD")));
        assertSelects(4);
        assertThat(priceBook).isEqualTo(legacy);
        assertThat(legacy.contents()).hasSize(20).first().satisfies(item -> assertThat(item.salePrice()).isEqualTo(new MoneyItem(1_020, "USD")));

        measure();
        var unspecified = productWebUseCase.searchProducts(null, null, ProductSortType.PRICE_DESC, 0, 20, null);
        assertSelects(4);
        assertThat(SqlProbe.SQL.get()).noneMatch(sql -> sql.contains("product_price") || sql.contains("sku_price"));
        assertThat(unspecified.contents()).hasSize(20).allSatisfy(item -> assertThat(item.salePrice()).isEqualTo(new MoneyItem(1_000, "KRW")));
    }

    /**
     * 추가 통화 가격행이 있는 상품(1)과 없는 쌍둥이(2)의 미지정 JSON 이 아이디만 빼고 같다. 단일 기준통화(KRW) fixture 에서 {@code ?currency=KRW} 는 미지정과 같고,
     * 기준통화 가격행이 아직 없는 이행 전 상품(3)도 기준통화 명시에 나온다.
     */
    @Test
    void unspecifiedListJsonIsIdenticalToTheTwinAndExplicitBaseCurrencyEqualsUnspecified() throws Exception {
        krwProduct(1, 10, 11);
        krwProduct(2, 20, 21);
        surcharge(11, 500);
        surcharge(21, 500);
        usdProduct(1, 1_237);
        usdSku(10, 0);
        usdSku(11, 40);
        seedVisibleProduct(3);
        sku(30, 3, "KRW", false);
        var json = tools.jackson.databind.json.JsonMapper.builder().build();

        var unspecified = productWebUseCase.searchProducts(null, null, ProductSortType.NEWEST, 0, 20, null);
        var withRows = unspecified.contents().stream().filter(item -> item.productId().equals("1")).findFirst().orElseThrow();
        var twin = unspecified.contents().stream().filter(item -> item.productId().equals("2")).findFirst().orElseThrow();
        assertThat(json.writeValueAsString(withRows).replace("\"productId\":\"1\"", "\"productId\":\"2\"")).isEqualTo(json.writeValueAsString(twin));
        assertThat(json.writeValueAsString(withRows)).doesNotContain("USD");

        for (ProductSortType sortType : ProductSortType.values()) {
            var explicit = withSelectableCurrencies(() -> productWebUseCase.searchProducts(null, null, sortType, 0, 20, "KRW"));
            assertThat(json.writeValueAsString(explicit)).as(sortType.name())
                .isEqualTo(json.writeValueAsString(productWebUseCase.searchProducts(null, null, sortType, 0, 20)));
        }
    }

    List<String> ids(String keyword, Long categoryId, ProductSortType sortType, String currency) {
        return withSelectableCurrencies(() -> productWebUseCase.searchProducts(keyword, categoryId, sortType, 0, 20, currency)).contents().stream()
            .map(ProductListItemResponse::productId).toList();
    }

    /** 보이는 KRW 기준 상품(1,000)과 판매중 SKU(추가금 0 · 재고 5), 기준통화 가격행 완비. */
    void krwProduct(long id, long... skuIds) {
        seedVisibleProduct(id);
        productPrice(1_000 + id * 10, id, "KRW", 1_000);
        for (long skuId : skuIds) {
            sku(skuId, id, "KRW", false);
            skuPrice(10_000 + skuId * 10, skuId, "KRW", 0);
            stock(skuId, 5);
        }
    }

    /** 보이는 USD 기준 상품과 판매중 SKU 하나(추가금 0 · 재고 5), 기준통화 가격행 완비. */
    void usdBaseProduct(long id, long amount, long skuId) {
        seedVisibleProduct(id);
        jdbc.update("update product.product set sale_price_currency='USD', sale_price_amount=? where id=?", amount, id);
        productPrice(1_000 + id * 10 + 1, id, "USD", amount);
        sku(skuId, id, "USD", false);
        skuPrice(10_000 + skuId * 10 + 1, skuId, "USD", 0);
        stock(skuId, 5);
    }

    void usdProduct(long productId, long amount) {
        productPrice(1_000 + productId * 10 + 1, productId, "USD", amount);
    }

    void usdSku(long skuId, long amount) {
        skuPrice(10_000 + skuId * 10 + 1, skuId, "USD", amount);
    }

    /** legacy 추가금과 그 기준통화(KRW) 가격행을 함께 바꾼다 — drift 없는 원천을 유지한다. */
    void surcharge(long skuId, long amount) {
        jdbc.update("update product.sku set additional_price_amount=? where id=?", amount, skuId);
        jdbc.update("update product.sku_price set additional_price_amount=? where sku_id=? and additional_price_currency='KRW'", amount, skuId);
    }

    void stopSku(long skuId) {
        jdbc.update("update product.sku set sale_status='STOP_SELLING' where id=?", skuId);
    }

    void stock(long skuId, long quantity) {
        jdbc.update("insert into product.stock (sku_id,available_quantity,stock_managed,created_at,updated_at) values (?,?,true,current_timestamp,current_timestamp)",
            skuId, quantity);
    }

    /** 값 {@code valueId}(이름 v값) 를 상품의 그룹에 넣는다 — 은퇴 그룹이면 그룹 {@code 상품*10+1}, 아니면 {@code 상품*10}. 그룹은 없을 때만 만든다. */
    void option(long productId, long valueId, boolean retiredValue, boolean retiredGroup) {
        long groupId = productId * 10 + (retiredGroup ? 1 : 0);
        if (jdbc.queryForObject("select count(*) from product.product_option_group where id=?", Long.class, groupId) == 0) {
            jdbc.update("insert into product.product_option_group (id,product_id,name,display_order,retired_at,created_at,updated_at)"
                + " values (?,?,?,0,?,current_timestamp,current_timestamp)",
                groupId, productId, "g" + groupId, retiredGroup ? java.sql.Timestamp.from(java.time.Instant.now()) : null);
        }
        jdbc.update("insert into product.product_option_value (id,product_id,option_group_id,name,display_order,retired_at,created_at,updated_at)"
            + " values (?,?,?,?,0,?,current_timestamp,current_timestamp)", valueId, productId, groupId, "v" + valueId,
            retiredValue ? java.sql.Timestamp.from(java.time.Instant.now()) : null);
    }

    /** 상품 1 — KRW 1,000, SKU 10(추가금 0) · 11(500) 판매중 · 재고 있음, 기준통화 가격행 완비와 USD 상품 1,237 · SKU 10 USD 0. */
    void seedUsdPricedProduct() {
        seedVisibleProduct(1);
        sku(10, 1, "KRW", false);
        sku(11, 1, "KRW", false);
        jdbc.update("update product.sku set additional_price_amount=500 where id=11");
        jdbc.update("insert into product.stock (sku_id,available_quantity,stock_managed,created_at,updated_at)"
            + " values (10,5,true,current_timestamp,current_timestamp),(11,5,true,current_timestamp,current_timestamp)");
        productPrice(100, 1, "KRW", 1_000);
        skuPrice(200, 10, "KRW", 0);
        skuPrice(201, 11, "KRW", 500);
        productPrice(101, 1, "USD", 1_237);
        skuPrice(202, 10, "USD", 0);
    }

    <T> T inMode(PriceSourceProperties.Mode mode, Supplier<T> call) {
        return mode == PriceSourceProperties.Mode.PRICE_BOOK ? inPriceBookMode(call) : call.get();
    }

    <T> T inPriceBookOrLegacy(PriceSourceProperties.Mode mode, Supplier<T> call) {
        return mode == PriceSourceProperties.Mode.PRICE_BOOK ? inPriceBookMode(skuInternalProcessor, call) : call.get();
    }

    /** 싱글턴 통화 판정 Processor 의 선택 통화 목록만 잠깐 KRW · USD 로 바꿔 부른다 — 컨텍스트 프로퍼티를 바꾸지 않고, 끝나면 원래 값으로 되돌린다. */
    <T> T withSelectableCurrencies(Supplier<T> call) {
        Object target = AopTestUtils.getUltimateTargetObject(storeCurrencyProcessor);
        StoreProperties original = (StoreProperties) ReflectionTestUtils.getField(target, "storeProperties");
        ReflectionTestUtils.setField(target, "storeProperties", new StoreProperties(original.features(), List.of(KRW, USD)));
        try {
            return call.get();
        } finally {
            ReflectionTestUtils.setField(target, "storeProperties", original);
        }
    }

    double excludedProducts(String reason) {
        var counter = meterRegistry.find(PriceSourceMetricsAdapter.EXCLUDED_PRODUCTS).tag(PriceSourceMetricsAdapter.REASON_TAG, reason).counter();
        return counter == null ? 0 : counter.count();
    }

    <T> T inPriceBookMode(Supplier<T> call) {
        return inPriceBookMode(productDetailProcessor, call);
    }

    /**
     * 싱글턴 Processor 의 가격 원천 모드를 PRICE_BOOK 으로 잠깐 바꿔 부른다. 컨텍스트 프로퍼티 · 빈 정의를 바꾸지 않으려고 필드만 교체하고,
     * 성공 · 실패와 무관하게 원래 값으로 되돌린다 — 다른 시험에 새지 않게 한다.
     */
    <T> T inPriceBookMode(Object processor, Supplier<T> call) {
        Object target = AopTestUtils.getUltimateTargetObject(processor);
        assertThat(AopUtils.isAopProxy(target)).isFalse();
        Object original = ReflectionTestUtils.getField(target, "priceSourceProperties");
        ReflectionTestUtils.setField(target, "priceSourceProperties", new PriceSourceProperties(PriceSourceProperties.Mode.PRICE_BOOK));
        LocaleContextHolder.setLocale(Locale.KOREAN);
        try {
            return call.get();
        } finally {
            LocaleContextHolder.resetLocaleContext();
            ReflectionTestUtils.setField(target, "priceSourceProperties", original);
            assertThat(ReflectionTestUtils.getField(target, "priceSourceProperties")).isSameAs(original);
        }
    }

    /** 고객에게 보이는 판매 중 상품(KRW 1,000)과 그 대표 카테고리. 가격행은 시험마다 넣는다. */
    void seedVisibleProduct(long id) {
        if (jdbc.queryForObject("select count(*) from product.category where id=?", Long.class, CATEGORY_ID) == 0) {
            jdbc.update("insert into product.category (id,parent_id,name,display_order,visible,created_at,updated_at)"
                + " values (?,null,'detail-category',0,true,current_timestamp,current_timestamp)", CATEGORY_ID);
        }
        product(id, "KRW", false);
        jdbc.update("update product.product set visible=true, sale_status='ON_SALE', sale_price_amount=1000 where id=?", id);
    }

    /** {@code ProductWebFacade#getProduct} 와 같은 read-only REPEATABLE_READ 호출자 TX. */
    TransactionTemplate callerTemplate() {
        var template = new TransactionTemplate(manager);
        template.setReadOnly(true);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return template;
    }

    /** 판매 중지 상품 1(KRW 1,000)과 판매 중지 SKU 10(추가금 0), 그와 같은 값의 기준통화 가격행 — drift 가 없는 정상 원천이다. */
    void seedPricedProduct() {
        product(1, "KRW", false);
        jdbc.update("update product.product set sale_price_amount=1000 where id=1");
        sku(10, 1, "KRW", true);
        productPrice(100, 1, "KRW", 1_000);
        skuPrice(200, 10, "KRW", 0);
    }

    void measure() {
        SqlProbe.SQL.set(new ArrayList<>());
    }

    void assertSelects(int count) {
        assertThat(SqlProbe.SQL.get()).hasSize(count).allMatch(sql -> sql.startsWith("select"));
    }

    List<?> storedRows() {
        return TABLES.stream().map(table -> jdbc.queryForList("select * from product." + table + " order by id")).toList();
    }

    void product(long id, String currency, boolean deleted) {
        jdbc.update("insert into product.product (id,category_id,name,sale_status,visible,sale_price_amount,sale_price_currency,"
                + "custom_order,preorder,version,created_at,updated_at,deleted_at) "
                + "values (?,999,?,'STOP_SELLING',false,0,?,false,false,0,current_timestamp,current_timestamp,?)",
            id, MARKER, currency, deleted ? java.sql.Timestamp.from(java.time.Instant.parse("2026-01-01T00:00:00Z")) : null);
    }

    void sku(long id, long productId, String currency, boolean stopped) {
        jdbc.update("insert into product.sku (id,product_id,option_value_key,additional_price_amount,additional_price_currency,"
            + "sale_status,created_at,updated_at) values (?,?,?,0,?,?,current_timestamp,current_timestamp)",
            id, productId, Long.toString(id), currency, stopped ? "STOP_SELLING" : "ON_SALE");
    }

    void productPrice(long id, long owner, String currency, long amount) {
        jdbc.update("insert into product.product_price (id,product_id,sale_price_amount,sale_price_currency,created_at,updated_at)"
            + " values (?,?,?,?,current_timestamp,current_timestamp)", id, owner, amount, currency);
    }

    void skuPrice(long id, long owner, String currency, long amount) {
        jdbc.update("insert into product.sku_price (id,sku_id,additional_price_amount,additional_price_currency,created_at,updated_at)"
            + " values (?,?,?,?,current_timestamp,current_timestamp)", id, owner, amount, currency);
    }
}
