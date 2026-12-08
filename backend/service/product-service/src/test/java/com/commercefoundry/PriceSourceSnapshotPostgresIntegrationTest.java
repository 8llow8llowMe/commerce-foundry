package com.commercefoundry;

import static com.commercefoundry.domainlayer.product.application.exception.PriceSourceSnapshotReadException.Reason.PRODUCT_MISSING;
import static com.commercefoundry.domainlayer.product.application.exception.PriceSourceSnapshotReadException.Reason.READ_FAILED;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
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
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.application.model.ProductSortType;
import com.commercefoundry.domainlayer.product.application.port.out.query.PriceSourceSnapshotQueryResult;
import com.commercefoundry.domainlayer.product.application.service.processor.PriceSourceSnapshotResolver;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Connection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@EnabledWithDockerOrOnCi
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=validate")
class PriceSourceSnapshotPostgresIntegrationTest extends PriceSourceSnapshotIntegrationTest {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/product-schema.sql");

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

    @Test
    void internalSkuReaderKeepsOnePriceSnapshotAcrossChunksDuringConcurrentEdit() {
        var productIds = LongStream.rangeClosed(1, 21).boxed().toList();
        for (long id : productIds) {
            seedReaderProduct(id, 1_000, 50);
            addZeroPriceSiblingSku(id);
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
        seedReaderProduct(1, 1_000, 0);
        seedReaderProduct(2, 1_100, 0);
        seedReaderProduct(3, 1_200, 0);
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

    private void seedReaderProduct(long id, long salePrice, long additionalPrice) {
        seedVisibleProduct(id);
        jdbc.update("update product.product set sale_price_amount=? where id=?", salePrice, id);
        sku(1_000 + id, id, "KRW", false);
        jdbc.update("update product.sku set additional_price_amount=?, option_value_key='' where id=?", additionalPrice, 1_000 + id);
        productPrice(100 + id, id, "KRW", salePrice);
        skuPrice(2_000 + id, 1_000 + id, "KRW", additionalPrice);
    }

    private void addZeroPriceSiblingSku(long productId) {
        long pricedSku = 1_000 + productId;
        long zeroSku = 3_000 + productId;
        jdbc.update("insert into product.product_option_group (id,product_id,name,display_order,created_at,updated_at)"
            + " values (?,?,'Size',0,current_timestamp,current_timestamp)", productId, productId);
        jdbc.update("insert into product.product_option_value (id,product_id,option_group_id,name,display_order,created_at,updated_at)"
            + " values (?,?,?,'Large',0,current_timestamp,current_timestamp),(?,?,?,'Small',1,current_timestamp,current_timestamp)",
            pricedSku, productId, productId, zeroSku, productId, productId);
        jdbc.update("update product.sku set option_value_key=? where id=?", Long.toString(pricedSku), pricedSku);
        sku(zeroSku, productId, "KRW", false);
        skuPrice(4_000 + productId, zeroSku, "KRW", 0);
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
