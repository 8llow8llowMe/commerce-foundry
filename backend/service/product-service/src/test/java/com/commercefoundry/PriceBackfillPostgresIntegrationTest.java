package com.commercefoundry;

import static com.commercefoundry.domainlayer.product.application.model.PriceMigrationPreflightModel.Finding.PRODUCT_PRICE_BASE_DRIFT;
import static com.commercefoundry.domainlayer.product.application.model.PriceMigrationPreflightModel.Finding.PRODUCT_PRICE_BASE_MISSING;
import static com.commercefoundry.domainlayer.product.application.model.PriceMigrationPreflightModel.Finding.SKU_PRICE_BASE_DRIFT;
import static com.commercefoundry.domainlayer.product.application.model.PriceMigrationPreflightModel.Finding.SKU_PRICE_BASE_MISSING;
import static com.commercefoundry.domainlayer.product.application.model.PriceMigrationPreflightModel.Verdict.READY;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import com.commercefoundry.domainlayer.product.application.command.ProductPricingUpdateCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.model.PriceBackfillModel.Mode;
import com.commercefoundry.domainlayer.product.application.model.PriceBackfillModel.Outcome;
import com.commercefoundry.domainlayer.product.application.model.PriceMigrationPreflightModel.Report;
import com.commercefoundry.domainlayer.product.application.port.in.PriceMigrationPreflightUseCase;
import com.commercefoundry.domainlayer.product.application.service.processor.LegacyPriceWriteProcessor;
import com.commercefoundry.domainlayer.product.domain.model.LegacyPriceWritePlan;
import com.commercefoundry.domainlayer.product.domain.model.ProductCurrencyPrice;
import com.commercefoundry.domainlayer.product.domain.model.SkuCurrencyPrice;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 운영과 같은 PostgreSQL 17 스키마 · 행 잠금 · 제약 이름에서 backfill 계약과 동시 writer 경합을 검증한다. */
@Testcontainers
@EnabledWithDockerOrOnCi
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=validate")
class PriceBackfillPostgresIntegrationTest extends PriceBackfillIntegrationTest {
    @Autowired PriceMigrationPreflightUseCase preflight;
    @MockitoSpyBean LegacyPriceWriteProcessor coordinator;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/product-schema.sql");

    @AfterEach
    void resetSpy() {
        reset(coordinator);
    }

    @Test
    void duplicateBaseRowInsertFromAnotherTransactionIsConflictNotServerError() {
        tx.executeWithoutResult(s -> prices.insertAll(List.of(new ProductCurrencyPrice(950020, KRW_PRODUCT, Money.of(1000, KRW), Money.of(1500, KRW))), List.of()));

        assertThatThrownBy(() -> tx.executeWithoutResult(s -> prices.insertAll(
            List.of(new ProductCurrencyPrice(950021, KRW_PRODUCT, Money.of(1000, KRW), Money.of(1500, KRW))), List.of())))
            .isInstanceOfSatisfying(ProductException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT));
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> prices.insertAll(List.of(),
            List.of(new SkuCurrencyPrice(950022, SKU + 4, Money.of(0, KRW))))))
            .isInstanceOfSatisfying(ProductException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT));
        assertThat(prices.findProductPrices(List.of(KRW_PRODUCT))).extracting(ProductCurrencyPrice::id).containsExactly(950020L);
    }

    /**
     * writer 가 부모 CAS 로 행을 잡은 채 가격을 쓰는 동안 backfill 이 같은 상품에 오면 fence 가 잠금을 기다리고,
     * writer 커밋 뒤 버전이 바뀌어 CONFLICT 로 건너뛴다. writer 의 값과 가격행은 덮이지 않는다.
     */
    @Test
    void backfillWaitsForWriterLockAndSkipsAsConflictWithoutOverwriting() throws Exception {
        var writerPrepared = new CountDownLatch(1);
        var releaseWriter = new CountDownLatch(1);
        var first = new java.util.concurrent.atomic.AtomicBoolean(true);
        // prepare 는 MANDATORY 라 Spring 프록시를 지나는 스텁 호출도 TX 안에서 한다(writer 시험과 같은 방식)
        tx.executeWithoutResult(s -> doAnswer(call -> {
            Object plan = call.callRealMethod();
            if (first.getAndSet(false)) { // writer 의 prepare 만 멈추고 backfill 의 prepare 는 그대로 둔다
                writerPrepared.countDown();
                await(releaseWriter);
            }
            return plan;
        }).when(coordinator).prepare(any(), any()));

        try (var executor = Executors.newFixedThreadPool(2)) {
            var writer = executor.submit(() -> products.updatePricing(new ProductPricingUpdateCommand(KRW_PRODUCT, 0, 99, Money.of(1200, KRW), null)));
            await(writerPrepared);
            var report = executor.submit(() -> backfill.run(Mode.APPLY));
            Thread.sleep(300);
            assertThat(report.isDone()).isFalse(); // fence 가 writer 의 행 잠금을 기다린다
            releaseWriter.countDown();
            writer.get(15, TimeUnit.SECONDS);
            var result = report.get(15, TimeUnit.SECONDS);
            assertThat(result.tally().count(Outcome.CONFLICT)).isEqualTo(1);
            assertThat(result.tally().count(Outcome.FILLED)).isEqualTo(2);
        } finally {
            releaseWriter.countDown();
        }

        assertThat(jdbc.queryForObject("select version from product.product where id = ?", Long.class, KRW_PRODUCT)).isEqualTo(1L);
        assertThat(prices.findProductPrices(List.of(KRW_PRODUCT))).singleElement().satisfies(price -> {
            assertThat(price.salePrice()).isEqualTo(Money.of(1200, KRW));
            assertThat(price.listPrice()).isNull();
        });
        assertThat(prices.findSkuPrices(List.of(SKU, SKU + 1))).hasSize(2);
    }

    @Test
    void applyResumesAfterInterruptedProductTransactionAndPreservesCommittedPriceRows() {
        var original = priceRows();
        var interruption = new DataAccessResourceFailureException("synthetic interruption after price inserts");
        // USD 상품의 INSERT가 flush된 뒤 실패시키고, 앞선 KRW 상품은 이미 커밋된 상태를 만든다.
        tx.executeWithoutResult(s -> doAnswer(call -> {
            call.callRealMethod();
            LegacyPriceWritePlan plan = call.getArgument(0);
            if (plan.skuInserts().stream().anyMatch(price -> price.skuId() == SKU + 2)) {
                assertThat(jdbc.queryForObject("select count(*) from product.sku_price where sku_id = ?", Long.class, SKU + 2))
                    .isEqualTo(1L);
                throw interruption;
            }
            return null;
        }).when(coordinator).write(any()));

        assertThatThrownBy(() -> backfill.run(Mode.APPLY)).isSameAs(interruption);
        var partial = priceRows();
        assertThat(partial.products()).hasSize(original.products().size() + 1).containsAll(original.products());
        assertThat(partial.skus()).hasSize(original.skus().size() + 2).containsAll(original.skus());
        assertThat(versions()).containsExactlyInAnyOrderEntriesOf(Map.of(KRW_PRODUCT, 1L, USD_PRODUCT, 0L, DELETED, 0L, COMPLETE, 0L));
        assertReadiness(preflight.run(), 1, 2);

        reset(coordinator);
        var resumed = backfill.run(Mode.APPLY);

        assertThat(resumed.before()).isEqualTo(READY);
        assertThat(resumed.tally().outcomes()).containsExactlyInAnyOrderEntriesOf(Map.of(
            Outcome.FILLED, 2L, Outcome.COMPLETE, 2L, Outcome.WOULD_FILL, 0L,
            Outcome.CONFLICT, 0L, Outcome.INVALID, 0L, Outcome.NOT_FOUND, 0L));
        assertThat(resumed.tally().productPrices()).isEqualTo(1);
        assertThat(resumed.tally().skuPrices()).isEqualTo(2);
        assertReadiness(resumed.after(), 0, 0);
        assertThat(versions()).containsExactlyInAnyOrderEntriesOf(Map.of(KRW_PRODUCT, 1L, USD_PRODUCT, 1L, DELETED, 1L, COMPLETE, 0L));
        assertThat(prices.findSkuPrices(List.of(SKU + 2))).singleElement()
            .satisfies(price -> assertThat(price.additionalPrice()).isEqualTo(Money.of(0, USD)));

        var complete = priceRows();
        assertThat(complete.products()).hasSize(partial.products().size() + 1).containsAll(partial.products());
        assertThat(complete.skus()).hasSize(partial.skus().size() + 2).containsAll(partial.skus());
        var completeVersions = versions();
        var again = backfill.run(Mode.APPLY);

        assertThat(again.tally().count(Outcome.COMPLETE)).isEqualTo(4);
        assertThat(again.tally().productPrices()).isZero();
        assertThat(again.tally().skuPrices()).isZero();
        assertThat(priceRows()).isEqualTo(complete);
        assertThat(versions()).isEqualTo(completeVersions);
    }

    private static void assertReadiness(Report report, long missingProducts, long missingSkus) {
        assertThat(report.verdict()).isEqualTo(READY);
        assertThat(report.count(PRODUCT_PRICE_BASE_DRIFT)).isZero();
        assertThat(report.count(SKU_PRICE_BASE_DRIFT)).isZero();
        assertThat(report.count(PRODUCT_PRICE_BASE_MISSING)).isEqualTo(missingProducts);
        assertThat(report.count(SKU_PRICE_BASE_MISSING)).isEqualTo(missingSkus);
    }

    private PriceRows priceRows() {
        return new PriceRows(
            jdbc.queryForList("select * from product.product_price where product_id in (?, ?, ?, ?) order by id",
                KRW_PRODUCT, USD_PRODUCT, DELETED, COMPLETE),
            jdbc.queryForList("select * from product.sku_price where sku_id in (?, ?, ?, ?, ?) order by id",
                SKU, SKU + 1, SKU + 2, SKU + 3, SKU + 4));
    }

    private record PriceRows(List<Map<String, Object>> products, List<Map<String, Object>> skus) { }

    private static void await(CountDownLatch latch) throws InterruptedException {
        if (!latch.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("transaction barrier timed out");
    }
}
