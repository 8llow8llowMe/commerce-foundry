package com.commercefoundry;

import static com.commercefoundry.domainlayer.product.application.exception.PriceSourceSnapshotReadException.Reason.PRODUCT_MISSING;
import static com.commercefoundry.domainlayer.product.application.exception.PriceSourceSnapshotReadException.Reason.READ_FAILED;
import static com.commercefoundry.domainlayer.product.domain.model.SaleStatus.ON_SALE;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.item.SkuInternalItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.ProductSkuItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.ProductDetailResponse;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.PriceBookRepositoryAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.PriceMigrationReadAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.ProductCategoryRepositoryAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.SkuAdminRepositoryAdapter;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.application.command.ProductPricingUpdateCommand;
import com.commercefoundry.domainlayer.product.application.command.SkuBulkUpdateCommand;
import com.commercefoundry.domainlayer.product.application.model.PriceBackfillModel.Mode;
import com.commercefoundry.domainlayer.product.application.model.PriceBackfillModel.Outcome;
import com.commercefoundry.domainlayer.product.application.model.PriceMigrationPreflightModel.Finding;
import com.commercefoundry.domainlayer.product.application.model.PriceMigrationPreflightModel.Verdict;
import com.commercefoundry.domainlayer.product.application.port.in.PriceBackfillUseCase;
import com.commercefoundry.domainlayer.product.application.port.in.PriceMigrationPreflightUseCase;
import com.commercefoundry.domainlayer.product.application.model.ProductSortType;
import com.commercefoundry.domainlayer.product.application.port.out.query.PriceSourceSnapshotQueryResult;
import com.commercefoundry.domainlayer.product.application.service.PriceBackfillFacade;
import com.commercefoundry.domainlayer.product.application.service.PriceMigrationPreflightFacade;
import com.commercefoundry.domainlayer.product.application.service.processor.LegacyPriceWriteProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.PriceBackfillProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.PriceBackfillProductProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.PriceMigrationPreflightProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.PriceSourceSnapshotResolver;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductAdminDetailProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductPricingUpdateProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.SkuBulkUpdateProcessor;
import com.commercefoundry.domainlayer.product.domain.model.ProductCurrencyPrice;
import com.commercefoundry.domainlayer.product.domain.model.SkuCurrencyPrice;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Connection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@EnabledWithDockerOrOnCi
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=validate")
@Import({PriceMigrationPreflightFacade.class, PriceMigrationPreflightProcessor.class, PriceMigrationReadAdapter.class,
    PriceBackfillFacade.class, PriceBackfillProcessor.class, PriceBackfillProductProcessor.class, LegacyPriceWriteProcessor.class,
    PriceBookRepositoryAdapter.class, ProductPricingUpdateProcessor.class, ProductAdminDetailProcessor.class,
    ProductCategoryRepositoryAdapter.class, SkuBulkUpdateProcessor.class, SkuAdminRepositoryAdapter.class})
class PriceSourceSnapshotPostgresIntegrationTest extends PriceSourceSnapshotIntegrationTest {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/product-schema.sql");

    @Autowired PriceMigrationPreflightUseCase preflight;
    @Autowired PriceBackfillUseCase backfill;
    @Autowired ProductPricingUpdateProcessor pricingWriter;
    @Autowired SkuBulkUpdateProcessor skuWriter;

    /** B7 점검 건수와 실제 가격 확정 reader를 같은 원장 상태에서 대조한다. */
    @ParameterizedTest
    @EnumSource(BasePriceRows.class)
    void preflightAndDryRunDistinguishCompleteMissingAndDriftedPriceSources(BasePriceRows rows) {
        seedUsdProduct(1, 1_237);
        seedUsdProduct(2, 2_501);
        jdbc.update("insert into product.product_option_group (id,product_id,name,display_order,created_at,updated_at)"
            + " values (2,2,'Size',0,current_timestamp,current_timestamp)");
        jdbc.update("insert into product.product_option_value (id,product_id,option_group_id,name,display_order,created_at,updated_at)"
            + " values (12,2,2,'Large',0,current_timestamp,current_timestamp),(20,2,2,'Small',1,current_timestamp,current_timestamp)");
        jdbc.update("update product.sku set option_value_key='12' where id=12");
        sku(20, 2, "USD", true);
        jdbc.update("update product.sku set additional_price_amount=17 where id=20");
        skuPrice(220, 20, "USD", 17);
        // 추가 통화 가격행은 판매중지 형제의 USD 기준통화 가격행을 대신할 수 없다.
        productPrice(302, 2, "KRW", 30_000);
        skuPrice(320, 20, "KRW", 500);
        switch (rows) {
            case COMPLETE -> { }
            case PRODUCT_MISSING -> jdbc.update("delete from product.product_price where id=102");
            case STOPPED_SKU_MISSING -> jdbc.update("delete from product.sku_price where id=220");
            case STOPPED_SKU_DRIFT -> jdbc.update("update product.sku_price set additional_price_amount=18 where id=220");
        }
        var storedBefore = storedRows();
        double missingBefore = excludedProducts("INVALID_PRICE_BOOK");
        double driftBefore = excludedProducts("LEGACY_DRIFT");
        var requestedSkus = List.of(12L, 11L);
        var healthySku = tuple("11", new MoneyItem(1_237, "USD"));
        var candidateSku = tuple("12", new MoneyItem(2_501, "USD"));

        measure();
        var report = preflight.run();
        assertThat(report.verdict()).isEqualTo(rows.verdict);
        assertThat(report.counts().entrySet()).allSatisfy(finding ->
            assertThat(finding.getValue()).as(finding.getKey().name()).isEqualTo(finding.getKey() == rows.finding ? 1L : 0L));

        var plan = backfill.run(Mode.DRY_RUN);
        assertThat(plan.before()).isEqualTo(rows.verdict);
        assertThat(plan.after()).isNull();
        if (rows.verdict == Verdict.BLOCKED) {
            assertThat(plan.tally()).isNull();
        } else {
            assertThat(plan.tally().count(Outcome.COMPLETE)).isEqualTo(rows == BasePriceRows.COMPLETE ? 2 : 1);
            assertThat(plan.tally().count(Outcome.WOULD_FILL)).isEqualTo(rows == BasePriceRows.COMPLETE ? 0 : 1);
            assertThat(plan.tally().productPrices()).isEqualTo(rows == BasePriceRows.PRODUCT_MISSING ? 1 : 0);
            assertThat(plan.tally().skuPrices()).isEqualTo(rows == BasePriceRows.STOPPED_SKU_MISSING ? 1 : 0);
        }

        assertThat(productWebUseCase.getProduct(2L).salePrice()).isEqualTo(new MoneyItem(2_501, "USD"));
        assertThat(skuInternalUseCase.getSkus(requestedSkus).skus()).extracting(SkuInternalItem::skuId, SkuInternalItem::salePrice)
            .containsExactly(candidateSku, healthySku);

        if (rows == BasePriceRows.COMPLETE) {
            assertThat(inPriceBookMode(() -> productWebUseCase.getProduct(2L)).salePrice()).isEqualTo(new MoneyItem(2_501, "USD"));
        } else {
            assertThatThrownBy(() -> inPriceBookMode(() -> productWebUseCase.getProduct(2L)))
                .isExactlyInstanceOf(IllegalStateException.class).hasMessage("상품 상세 가격 원천을 사용할 수 없습니다").hasNoCause();
        }
        var authoritative = inPriceBookMode(skuInternalProcessor, () -> skuInternalUseCase.getSkus(requestedSkus));
        assertThat(authoritative.skus()).extracting(SkuInternalItem::skuId, SkuInternalItem::salePrice)
            .containsExactlyElementsOf(rows == BasePriceRows.COMPLETE ? List.of(candidateSku, healthySku) : List.of(healthySku));
        assertThat(excludedProducts("INVALID_PRICE_BOOK") - missingBefore)
            .isEqualTo(rows == BasePriceRows.PRODUCT_MISSING || rows == BasePriceRows.STOPPED_SKU_MISSING ? 1.0 : 0.0);
        assertThat(excludedProducts("LEGACY_DRIFT") - driftBefore).isEqualTo(rows == BasePriceRows.STOPPED_SKU_DRIFT ? 1.0 : 0.0);
        assertThat(SqlProbe.SQL.get()).isNotEmpty().allMatch(sql -> sql.startsWith("select"));
        assertThat(storedRows()).isEqualTo(storedBefore);
    }

    private void seedUsdProduct(long id, long salePrice) {
        seedVisibleProduct(id);
        jdbc.update("update product.product set sale_price_amount=?, sale_price_currency='USD' where id=?", salePrice, id);
        long skuId = 10 + id;
        sku(skuId, id, "USD", false);
        jdbc.update("update product.sku set option_value_key='' where id=?", skuId);
        productPrice(100 + id, id, "USD", salePrice);
        skuPrice(200 + skuId, skuId, "USD", 0);
    }

    private enum BasePriceRows {
        COMPLETE(Verdict.READY, null),
        PRODUCT_MISSING(Verdict.READY, Finding.PRODUCT_PRICE_BASE_MISSING),
        STOPPED_SKU_MISSING(Verdict.READY, Finding.SKU_PRICE_BASE_MISSING),
        STOPPED_SKU_DRIFT(Verdict.BLOCKED, Finding.SKU_PRICE_BASE_DRIFT);

        private final Verdict verdict;
        private final Finding finding;

        BasePriceRows(Verdict verdict, Finding finding) {
            this.verdict = verdict;
            this.finding = finding;
        }
    }

    /**
     * 상세 경로(D3) — 호출자가 상품·SKU 를 먼저 읽은 뒤 다른 TX 가 legacy 컬럼과 가격행을 같이 바꿔 커밋해도, 같은 TX 의 참여 snapshot 은 처음 시점 값을 돌려주고
     * resolve 는 가짜 drift 없이 성공한다. PostgreSQL 에만 둔다 — H2 2.x 의 REPEATABLE_READ 는 표마다 처음 접근할 때 snapshot 을 잡아,
     * 첫 읽기 뒤 처음 닿는 가격행 표에는 다른 TX 커밋이 보여 LEGACY_DRIFT 가 난다(운영 DB 인 PostgreSQL 은 TX 의 첫 문장에서 한 snapshot).
     */
    @Test
    void currentTransactionReadKeepsTheCallerSnapshotDespiteConcurrentCommit() {
        seedPricedProduct();
        callerTemplate().executeWithoutResult(status -> {
            assertThat(jdbc.queryForObject("show transaction_isolation", String.class)).isEqualTo("repeatable read");
            assertThat(jdbc.queryForObject("show transaction_read_only", String.class)).isEqualTo("on");
            assertThat(em.find(ProductEntity.class, 1L)).as("호출자 선행 읽기").isNotNull();
            assertThat(jdbc.queryForObject("select additional_price_amount from product.sku where id=10", Long.class)).isZero();
            CompletableFuture.runAsync(() -> new TransactionTemplate(manager).executeWithoutResult(writer -> {
                jdbc.update("update product.product set sale_price_amount=1007, version=version+1 where id=1");
                jdbc.update("update product.sku set additional_price_amount=7 where id=10");
                jdbc.update("update product.product_price set sale_price_amount=1007 where id=100");
                jdbc.update("update product.sku_price set additional_price_amount=7 where id=200");
            })).orTimeout(3, TimeUnit.SECONDS).join();
            measure();
            var projection = PriceSourceSnapshotResolver.resolve(port.readByProductIdsInCurrentTransaction(List.of(1L))).getFirst();
            assertSelects(4);
            assertThat(projection.product().salePrice()).isEqualTo(Money.of(1_000, KRW));
            assertThat(projection.skus()).singleElement().satisfies(sku -> assertThat(sku.additionalPrice()).isEqualTo(Money.zero(KRW)));
        });
        callerTemplate().executeWithoutResult(status -> {
            var projection = PriceSourceSnapshotResolver.resolve(port.readByProductIdsInCurrentTransaction(List.of(1L))).getFirst();
            assertThat(projection.product().salePrice()).isEqualTo(Money.of(1_007, KRW));
            assertThat(projection.skus().getFirst().additionalPrice()).isEqualTo(Money.of(7, KRW));
        });
    }

    @Test
    void writerCommitsBetweenQueriesButAllFourSourcesUseTheFirstSnapshot() {
        seedFourSources();
        measure();
        SqlProbe.beforeSecond(() -> {
            assertThat(jdbc.queryForObject("show transaction_isolation", String.class)).isEqualTo("repeatable read");
            assertThat(jdbc.queryForObject("show transaction_read_only", String.class)).isEqualTo("on");
            CompletableFuture.runAsync(() -> new TransactionTemplate(manager).executeWithoutResult(status -> {
                jdbc.update("update product.product set sale_price_amount=7, version=version+1 where id=1");
                jdbc.update("update product.sku set additional_price_amount=7 where id=10");
                jdbc.update("update product.product_price set sale_price_amount=7 where id=100");
                jdbc.update("update product.sku_price set additional_price_amount=7 where id=200");
            })).orTimeout(3, TimeUnit.SECONDS).join();
        });
        try {
            assertVersionAndAmounts(port.readByProductIds(List.of(1L)), 0, 0);
            assertSelects(4);
        } finally {
            SqlProbe.BEFORE_EXECUTION.remove();
        }
        measure();
        assertVersionAndAmounts(port.readByProductIds(List.of(1L)), 1, 7);
        assertSelects(4);
    }

    @ParameterizedTest(name = "storefront snapshot: {0}")
    @EnumSource(value = CurrencyCode.class, names = {"KRW", "USD"})
    void publicDetailKeepsOnePriceVersionWhenProductAndSkuWritersCommitDuringTheRead(CurrencyCode currency) {
        CurrencyCode other = currency == KRW ? USD : KRW;
        long basePrice = currency == KRW ? 39_000 : 1_237;
        long newBasePrice = basePrice + 200;
        long listPrice = basePrice + 1_000;
        long newListPrice = listPrice + 300;
        long surcharge = 50;
        long newSurcharge = 75;
        seedReaderProduct(1, basePrice, surcharge, currency);
        addZeroPriceSiblingSku(1, currency);
        jdbc.update("update product.product set list_price_amount=?, list_price_currency=? where id=1", listPrice, currency.name());
        jdbc.update("update product.product_price set list_price_amount=?, list_price_currency=? where id=101", listPrice, currency.name());
        productPrice(501, 1, other.name(), 7_777);
        skuPrice(5_001, 3_001, other.name(), 0);

        AtomicBoolean committed = new AtomicBoolean();
        var during = inPriceBookMode(() -> {
            measure();
            SqlProbe.BEFORE_EXECUTION.set(sql -> {
                if (readsTable(sql, "sku")) {
                    // 공개 상세가 상품을 읽은 뒤, 첫 SKU와 가격행을 읽기 전에 기존 writer의 커밋을 끼워 넣는다.
                    SqlProbe.BEFORE_EXECUTION.remove();
                    assertThat(SqlProbe.SQL.get()).anyMatch(statement -> readsTable(statement, "product"));
                    assertThat(SqlProbe.SQL.get()).noneMatch(statement ->
                        readsTable(statement, "product_price") || readsTable(statement, "sku_price"));
                    var writer = new TransactionTemplate(manager);
                    writer.setTimeout(5);
                    CompletableFuture.runAsync(() -> writer.executeWithoutResult(status -> {
                        var edited = pricingWriter.update(new ProductPricingUpdateCommand(1, 0, 99,
                            Money.of(newBasePrice, currency), Money.of(newListPrice, currency)));
                        assertThat(edited.product().version()).isEqualTo(1L);
                        skuWriter.replace(new SkuBulkUpdateCommand(1, 1, 99, List.of(
                            new SkuBulkUpdateCommand.Item(1_001, Money.of(newSurcharge, currency), ON_SALE, null, null),
                            new SkuBulkUpdateCommand.Item(3_001, Money.zero(currency), ON_SALE, null, null))));
                    })).orTimeout(10, TimeUnit.SECONDS).join();
                    committed.set(true);
                    assertThat(jdbc.queryForObject("select version from product.product where id=1", Long.class)).isZero();
                }
            });
            try {
                return productWebUseCase.getProduct(1);
            } finally {
                SqlProbe.BEFORE_EXECUTION.remove();
            }
        });
        assertThat(committed).isTrue();
        assertThat(SqlProbe.SQL.get()).anyMatch(sql -> readsTable(sql, "product_price"));
        assertThat(SqlProbe.SQL.get()).anyMatch(sql -> readsTable(sql, "sku_price"));
        assertPublishedPrices(during, currency, basePrice, listPrice, surcharge);

        var fresh = inPriceBookMode(() -> productWebUseCase.getProduct(1));
        assertPublishedPrices(fresh, currency, newBasePrice, newListPrice, newSurcharge);
        assertPublishedPrices(productWebUseCase.getProduct(1), currency, newBasePrice, newListPrice, newSurcharge);
        var stored = port.readByProductIds(List.of(1L));
        assertThat(stored.products()).singleElement().satisfies(product -> {
            assertThat(product.version()).isEqualTo(2L);
            assertThat(product.salePrice()).isEqualTo(Money.of(newBasePrice, currency));
            assertThat(product.listPrice()).isEqualTo(Money.of(newListPrice, currency));
        });
        assertThat(stored.productPrices()).extracting(ProductCurrencyPrice::salePrice, ProductCurrencyPrice::listPrice)
            .containsExactlyInAnyOrder(tuple(Money.of(newBasePrice, currency), Money.of(newListPrice, currency)),
                tuple(Money.of(7_777, other), null));
        assertThat(stored.skuPrices()).extracting(SkuCurrencyPrice::skuId, SkuCurrencyPrice::additionalPrice)
            .containsExactlyInAnyOrder(tuple(1_001L, Money.of(newSurcharge, currency)), tuple(3_001L, Money.zero(currency)),
                tuple(3_001L, Money.zero(other)));
    }

    private static void assertPublishedPrices(ProductDetailResponse detail, CurrencyCode currency,
        long basePrice, long listPrice, long surcharge) {
        assertThat(detail.productId()).isEqualTo("1");
        assertThat(detail.salePrice()).isEqualTo(new MoneyItem(basePrice, currency.name()));
        assertThat(detail.listPrice()).isEqualTo(new MoneyItem(listPrice, currency.name()));
        assertThat(detail.skus()).extracting(ProductSkuItem::skuId, ProductSkuItem::additionalPrice, ProductSkuItem::salePrice)
            .containsExactlyInAnyOrder(
                tuple("1001", new MoneyItem(surcharge, currency.name()), new MoneyItem(basePrice + surcharge, currency.name())),
                tuple("3001", new MoneyItem(0, currency.name()), new MoneyItem(basePrice, currency.name())));
    }

    @Test
    void internalSkuReaderKeepsOnePriceSnapshotAcrossChunksDuringConcurrentEdit() {
        var productIds = LongStream.rangeClosed(1, 21).boxed().toList();
        for (long id : productIds) {
            seedReaderProduct(id, 1_000, 50, KRW);
            addZeroPriceSiblingSku(id, KRW);
        }
        // 요청 순서를 묶음의 상품 ID 정렬 순서와 다르게 둔다.
        var requestedSkus = productIds.reversed().stream().map(id -> id + 1_000).toList();
        double driftBefore = excludedProducts("LEGACY_DRIFT");
        var current = inPriceBookMode(skuInternalProcessor, () -> {
            measure();
            SqlProbe.BEFORE_EXECUTION.set(sql -> {
                var statements = SqlProbe.SQL.get();
                if (readsTable(sql, "product") && statements.size() > 1 && readsTable(statements.get(statements.size() - 2), "sku_price")) {
                    // 첫 묶음을 모두 읽은 뒤 두 번째 묶음의 첫 SELECT가 실행되기 전에 편집을 커밋한다.
                    var writer = new TransactionTemplate(manager);
                    writer.setTimeout(5);
                    CompletableFuture.runAsync(() -> writer.executeWithoutResult(status -> {
                        editReaderProduct(1, 1_200, 75);
                        editReaderProduct(21, 1_400, 125);
                    })).orTimeout(10, TimeUnit.SECONDS).join();
                }
            });
            try {
                return skuInternalUseCase.getSkus(requestedSkus);
            } finally {
                SqlProbe.BEFORE_EXECUTION.remove();
            }
        });
        assertThat(SqlProbe.SQL.get()).filteredOn(sql -> readsTable(sql, "product_price")).hasSize(2);
        assertThat(SqlProbe.SQL.get()).filteredOn(sql -> readsTable(sql, "sku_price")).hasSize(2);
        assertThat(current.skus()).extracting(SkuInternalItem::skuId).containsExactlyElementsOf(requestedSkus.stream().map(String::valueOf).toList());
        assertThat(current.skus()).allSatisfy(sku -> {
            assertThat(sku.salePrice()).isEqualTo(new MoneyItem(1_050, "KRW"));
            assertThat(sku.additionalPrice()).isEqualTo(new MoneyItem(50, "KRW"));
        });
        assertThat(excludedProducts("LEGACY_DRIFT")).isEqualTo(driftBefore);

        var next = inPriceBookMode(skuInternalProcessor, () -> skuInternalUseCase.getSkus(List.of(1_021L, 1_001L)));
        assertThat(next.skus()).extracting(SkuInternalItem::skuId, SkuInternalItem::salePrice, SkuInternalItem::additionalPrice).containsExactly(
            tuple("1021", new MoneyItem(1_525, "KRW"), new MoneyItem(125, "KRW")),
            tuple("1001", new MoneyItem(1_275, "KRW"), new MoneyItem(75, "KRW")));
    }

    @Test
    void priceBookReadersRejectMissingAndDriftWhileCatalogListKeepsLegacyProjection() {
        seedReaderProduct(1, 1_000, 0, KRW);
        seedReaderProduct(2, 1_100, 0, KRW);
        seedReaderProduct(3, 1_200, 0, KRW);
        jdbc.update("update product.product_price set sale_price_amount=900 where id=102");
        jdbc.update("delete from product.sku_price where id=2003");
        productPrice(203, 3, "USD", 1_237);
        skuPrice(3_003, 1_003, "USD", 0);
        var storedBefore = storedRows();
        double driftBefore = excludedProducts("LEGACY_DRIFT");
        double missingBefore = excludedProducts("INVALID_PRICE_BOOK");

        measure();
        var list = productWebUseCase.searchProducts(null, null, ProductSortType.PRICE_ASC, 0, 20);
        assertThat(list.contents()).extracting(item -> item.productId(), item -> item.salePrice()).containsExactly(
            tuple("1", new MoneyItem(1_000, "KRW")),
            tuple("2", new MoneyItem(1_100, "KRW")),
            tuple("3", new MoneyItem(1_200, "KRW")));
        assertThat(SqlProbe.SQL.get()).isNotEmpty().allSatisfy(sql -> assertThat(sql).doesNotContain("product.product_price", "product.sku_price"));

        inPriceBookMode(() -> {
            assertThat(productWebUseCase.getProduct(1L).salePrice()).isEqualTo(new MoneyItem(1_000, "KRW"));
            for (long productId : List.of(2L, 3L)) {
                assertThatThrownBy(() -> productWebUseCase.getProduct(productId)).isExactlyInstanceOf(IllegalStateException.class)
                    .hasMessage("상품 상세 가격 원천을 사용할 수 없습니다").hasNoCause();
            }
            return null;
        });

        var ids = List.of(1_003L, 1_001L, 1_002L);
        var authoritative = inPriceBookMode(skuInternalProcessor, () -> skuInternalUseCase.getSkus(ids));
        assertThat(authoritative.skus()).extracting(SkuInternalItem::skuId, SkuInternalItem::salePrice)
            .containsExactly(tuple("1001", new MoneyItem(1_000, "KRW")));
        assertThat(excludedProducts("LEGACY_DRIFT") - driftBefore).isEqualTo(1.0);
        assertThat(excludedProducts("INVALID_PRICE_BOOK") - missingBefore).isEqualTo(1.0);
        assertThat(skuInternalUseCase.getSkus(ids).skus()).extracting(SkuInternalItem::skuId, SkuInternalItem::salePrice).containsExactly(
            tuple("1003", new MoneyItem(1_200, "KRW")),
            tuple("1001", new MoneyItem(1_000, "KRW")),
            tuple("1002", new MoneyItem(1_100, "KRW")));
        assertThat(storedRows()).isEqualTo(storedBefore);
    }

    private void seedReaderProduct(long id, long salePrice, long additionalPrice, CurrencyCode currency) {
        seedVisibleProduct(id);
        jdbc.update("update product.product set sale_price_amount=?, sale_price_currency=? where id=?", salePrice, currency.name(), id);
        sku(1_000 + id, id, currency.name(), false);
        jdbc.update("update product.sku set additional_price_amount=?, option_value_key='' where id=?", additionalPrice, 1_000 + id);
        productPrice(100 + id, id, currency.name(), salePrice);
        skuPrice(2_000 + id, 1_000 + id, currency.name(), additionalPrice);
    }

    private void addZeroPriceSiblingSku(long productId, CurrencyCode currency) {
        long pricedSku = 1_000 + productId;
        long zeroSku = 3_000 + productId;
        jdbc.update("insert into product.product_option_group (id,product_id,name,display_order,created_at,updated_at)"
            + " values (?,?,'Size',0,current_timestamp,current_timestamp)", productId, productId);
        jdbc.update("insert into product.product_option_value (id,product_id,option_group_id,name,display_order,created_at,updated_at)"
            + " values (?,?,?,'Large',0,current_timestamp,current_timestamp),(?,?,?,'Small',1,current_timestamp,current_timestamp)",
            pricedSku, productId, productId, zeroSku, productId, productId);
        jdbc.update("update product.sku set option_value_key=? where id=?", Long.toString(pricedSku), pricedSku);
        sku(zeroSku, productId, currency.name(), false);
        skuPrice(4_000 + productId, zeroSku, currency.name(), 0);
    }

    private void editReaderProduct(long id, long salePrice, long additionalPrice) {
        jdbc.update("update product.product set sale_price_amount=?, version=version+1 where id=?", salePrice, id);
        jdbc.update("update product.sku set additional_price_amount=? where id=?", additionalPrice, 1_000 + id);
        jdbc.update("update product.product_price set sale_price_amount=? where id=?", salePrice, 100 + id);
        jdbc.update("update product.sku_price set additional_price_amount=? where id=?", additionalPrice, 2_000 + id);
    }

    private static boolean readsTable(String sql, String table) {
        return sql.startsWith("select") && sql.contains(" from product." + table + " ");
    }

    @Test
    void dirtyCallerIsSuspendedAndResumedAfterSuccessAndFailureWithoutFlush() {
        seedFourSources();
        var before = storedRows();
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            var caller = em.find(ProductEntity.class, 1L);
            ReflectionTestUtils.setField(caller, "name", "dirty-caller");
            measure();
            assertThat(port.readByProductIds(List.of(1L)).products().getFirst().name()).isEqualTo(MARKER);
            assertSelects(4);
            measure();
            PriceSourceSnapshotRepositoryAdapterTest.assertFailure(catchThrowable(() -> port.readByProductIds(List.of(99L))), PRODUCT_MISSING);
            assertSelects(1);
            assertThat(em.contains(caller)).isTrue();
            assertThat(caller.getName()).isEqualTo("dirty-caller");
            assertThat(storedRows()).isEqualTo(before);
            status.setRollbackOnly();
        });
        assertThat(storedRows()).isEqualTo(before);
    }

    @Test
    void accessExclusiveLockTriggersServerQueryTimeoutAndReleasesTheReadConnection() throws Exception {
        seedFourSources();
        var before = storedRows();
        var pool = dataSource.unwrap(com.zaxxer.hikari.HikariDataSource.class);
        var logger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try (Connection blocker = dataSource.getConnection(); var statement = blocker.createStatement()) {
            blocker.setAutoCommit(false);
            try {
                statement.execute("lock table product.product in access exclusive mode");
                int borrowed = pool.getHikariPoolMXBean().getActiveConnections();
                measure();
                long start = System.nanoTime();
                PriceSourceSnapshotRepositoryAdapterTest.assertFailure(catchThrowable(() -> port.readByProductIds(List.of(1L))), READ_FAILED);
                assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isBetween(1000L, 4500L);
                assertSelects(1);
                assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isEqualTo(borrowed);
                assertThat(events.list).anyMatch(event -> event.getFormattedMessage().contains("57014"));
                assertThat(events.list).allSatisfy(event -> {
                    assertThat(event.getFormattedMessage()).doesNotContain(MARKER);
                    if (event.getThrowableProxy() != null) {
                        assertThat(ThrowableProxyUtil.asString(event.getThrowableProxy())).doesNotContain(MARKER);
                    }
                });
            } finally {
                blocker.rollback();
            }
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
        assertVersionAndAmounts(port.readByProductIds(List.of(1L)), 0, 0);
        assertThat(storedRows()).isEqualTo(before);
    }

    private void seedFourSources() {
        product(1, "KRW", false);
        sku(10, 1, "KRW", false);
        productPrice(100, 1, "KRW", 0);
        skuPrice(200, 10, "KRW", 0);
    }

    private void assertVersionAndAmounts(PriceSourceSnapshotQueryResult view, long version, long amount) {
        assertThat(view.products().getFirst().version()).isEqualTo(version);
        assertThat(view.products().getFirst().salePrice()).isEqualTo(Money.of(amount, KRW));
        assertThat(view.skus().getFirst().additionalPrice()).isEqualTo(Money.of(amount, KRW));
        assertThat(view.productPrices().getFirst().salePrice()).isEqualTo(Money.of(amount, KRW));
        assertThat(view.skuPrices().getFirst().additionalPrice()).isEqualTo(Money.of(amount, KRW));
    }
}
