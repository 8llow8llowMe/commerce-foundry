package com.commercefoundry;

import static com.commercefoundry.domainlayer.product.domain.model.SaleStatus.ON_SALE;
import static com.commercefoundry.domainlayer.product.domain.model.SaleStatus.STOP_SELLING;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import com.commercefoundry.domainlayer.product.application.command.OptionRetirementCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductCurrencyPricesUpdateCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductCurrencyPricesUpdateCommand.CurrencyChange;
import com.commercefoundry.domainlayer.product.application.command.ProductCurrencyPricesUpdateCommand.Pricing;
import com.commercefoundry.domainlayer.product.application.command.ProductPricingUpdateCommand;
import com.commercefoundry.domainlayer.product.application.command.SkuAddCommand;
import com.commercefoundry.domainlayer.product.application.command.SkuBulkUpdateCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.exception.SkuAdminException;
import com.commercefoundry.domainlayer.product.application.model.PriceBackfillModel.Mode;
import com.commercefoundry.domainlayer.product.application.model.PriceBackfillModel.Outcome;
import com.commercefoundry.domainlayer.product.application.port.in.PriceBackfillUseCase;
import com.commercefoundry.domainlayer.product.application.port.in.ProductAdminUseCase;
import com.commercefoundry.domainlayer.product.application.port.in.SkuAdminUseCase;
import com.commercefoundry.domainlayer.product.application.service.processor.LegacyPriceWriteProcessor;
import com.commercefoundry.domainlayer.product.domain.model.LegacyPriceWritePlan;
import com.commercefoundry.domainlayer.product.domain.model.ProductCurrencyPrice;
import com.commercefoundry.domainlayer.product.domain.model.SkuCurrencyPrice;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 운영과 같은 PostgreSQL 17 스키마 · 행 잠금 · 제약 이름에서 추가 통화 편집 (#20 B2) 을 다시 돌리고, 같은 상품 행을 잡는 다른 쓰기와의 경합을 본다.
 * 편집 · 다섯 legacy writer · 가격 backfill 은 모두 부모 상품 행을 먼저 잡으므로 늦은 쪽은 잠금을 기다린 뒤 409 로 끝나고 이긴 쪽의 가격행을 덮지 않는다.
 * 상품 등록(CREATE)은 새 상품 행을 만들어 같은 행을 다투지 않는다.
 */
@Testcontainers
@EnabledWithDockerOrOnCi
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=validate")
class ProductCurrencyPricePostgresIntegrationTest extends ProductCurrencyPriceAdminIntegrationTest {
    @Autowired ProductAdminUseCase products;
    @Autowired SkuAdminUseCase skus;
    @Autowired PriceBackfillUseCase backfill;
    @MockitoSpyBean LegacyPriceWriteProcessor coordinator;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/product-schema.sql");

    enum Writer { PRICING, ADD, BULK, RETIRE }

    @AfterEach
    void resetCoordinator() {
        reset(coordinator);
    }

    @Test
    @DisplayName("같은 버전의 편집 두 개 — 먼저 잠근 쪽이 커밋하고 늦은 쪽은 잠금을 기다린 뒤 409 PRODUCT_010 이다")
    void concurrentEditsSerializeOnTheProductRow() throws Exception {
        var outcome = race(() -> edit(1237), () -> edit(1500));

        assertThat(outcome.loser()).isEqualTo("PRODUCT_010");
        assertThat(version(ID)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select sale_price_amount from product.product_price where product_id = ? and sale_price_currency = 'USD'",
            Long.class, ID)).isEqualTo(1237L);
    }

    @ParameterizedTest
    @EnumSource(Writer.class)
    @DisplayName("편집이 상품 행을 잡은 동안 온 legacy writer 는 잠금을 기다린 뒤 409 이고, 편집한 USD 행과 기준행은 그대로다")
    void editWinsOverLegacyWriter(Writer writer) throws Exception {
        var outcome = race(() -> edit(1237), () -> mutate(writer));

        assertThat(outcome.loser()).isIn("PRODUCT_010", "SKU_ADMIN_002");
        assertThat(version(ID)).isEqualTo(1);
        assertThat(skuRows(USD)).containsExactly(List.of(SKU, 0L), List.of(SKU + 1, 350L));
        assertThat(skuRows(KRW)).containsExactly(List.of(SKU, 0L), List.of(SKU + 1, 500L), List.of(SKU + 2, 0L));
        assertThat(jdbc.queryForObject("select sale_price_amount from product.product where id = ?", Long.class, ID)).isEqualTo(1000L);
    }

    @ParameterizedTest
    @EnumSource(Writer.class)
    @DisplayName("legacy writer 가 상품 행을 잡은 동안 온 편집은 잠금을 기다린 뒤 409 PRODUCT_010 이고 USD 행을 남기지 않는다")
    void legacyWriterWinsOverEdit(Writer writer) throws Exception {
        var outcome = race(() -> mutate(writer), () -> edit(1237));

        assertThat(outcome.loser()).isEqualTo("PRODUCT_010");
        assertThat(version(ID)).isEqualTo(1);
        assertThat(skuRows(USD)).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from product.product_price where product_id = ? and sale_price_currency = 'USD'", Long.class, ID))
            .isZero();
    }

    @Test
    @DisplayName("편집이 상품 행을 잡은 동안 돈 가격 backfill 은 fence 에서 기다린 뒤 그 상품을 CONFLICT 로 건너뛰고 나머지를 채운다")
    void backfillSkipsProductHeldByEdit() throws Exception {
        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        pauseFirstPrepare(held, release);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var editor = executor.submit(() -> edit(1237));
            await(held);
            var report = executor.submit(() -> backfill.run(Mode.APPLY));
            Thread.sleep(300);
            assertThat(report.isDone()).as("fence 가 편집의 행 잠금을 기다린다").isFalse();
            release.countDown();
            assertThat(editor.get(15, TimeUnit.SECONDS)).isEqualTo("OK");
            var result = report.get(15, TimeUnit.SECONDS);
            assertThat(result.tally().count(Outcome.CONFLICT)).isEqualTo(1);
            assertThat(result.tally().count(Outcome.FILLED)).isEqualTo(2);
        } finally {
            release.countDown();
        }
        assertThat(version(ID)).isEqualTo(1);
        assertThat(skuRows(USD)).containsExactly(List.of(SKU, 0L), List.of(SKU + 1, 350L));
        assertThat(skuRows(KRW)).hasSize(3);
        assertThat(jdbc.queryForObject("select count(*) from product.product_price where product_id = ?", Long.class, ID)).isEqualTo(2L);
    }

    @Test
    @DisplayName("가격 backfill 이 fence 로 상품 행을 잡은 동안 온 편집은 잠금을 기다린 뒤 409 PRODUCT_010 이다 — 기준행 1개(KRW) · USD 0개 · 버전 1")
    void backfillWinsOverEdit() throws Exception {
        // prepareBackfill 은 fence 전에 돈다(행 잠금 없음) — 잠금을 쥔 채 멈추려면 fence 뒤 첫 쓰기에서 멈춘다
        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = new AtomicBoolean(true);
        tx.executeWithoutResult(s -> doAnswer(call -> {
            LegacyPriceWritePlan plan = call.getArgument(0);
            boolean target = plan.productInserts().stream().anyMatch(row -> row.productId() == ID);
            if (target && first.getAndSet(false)) {
                held.countDown();
                await(release);
            }
            call.callRealMethod();
            return null;
        }).when(coordinator).write(any()));

        try (var executor = Executors.newFixedThreadPool(2)) {
            var report = executor.submit(() -> backfill.run(Mode.APPLY));
            await(held);
            var editor = executor.submit(() -> edit(1237));
            Thread.sleep(300);
            assertThat(editor.isDone()).as("편집이 backfill 의 행 잠금을 기다린다").isFalse();
            release.countDown();
            var result = report.get(15, TimeUnit.SECONDS);
            assertThat(result.tally().count(Outcome.FILLED)).as("삭제 상품 포함 세 상품").isEqualTo(3);
            assertThat(result.tally().count(Outcome.CONFLICT)).isZero();
            assertThat(editor.get(15, TimeUnit.SECONDS)).isEqualTo("PRODUCT_010");
        } finally {
            release.countDown();
        }
        assertThat(version(ID)).isEqualTo(1);
        assertThat(jdbc.queryForList("select sale_price_currency from product.product_price where product_id = ?", String.class, ID)).containsExactly("KRW");
        assertThat(skuRows(KRW)).hasSize(3);
        assertThat(skuRows(USD)).isEmpty();
    }

    /** 저장된 USD 행(상품 1 + SKU 2)을 지우거나 고치는 편집과 그 행을 건드리지 않는 legacy writer 의 맞대결. */
    enum Contest {
        CURRENCY_NULL_VS_BULK(Writer.BULK, new CurrencyChange(USD, null), List.of()),
        CURRENCY_NULL_VS_RETIRE(Writer.RETIRE, new CurrencyChange(USD, null), List.of()),
        SKU_NULL_VS_ADD(Writer.ADD, new CurrencyChange(USD, new Pricing(1237, null, Map.of(), Set.of(SKU + 1))),
            List.of(List.of(SEEDED_PRODUCT, ID, 1237L), List.of(SEEDED_PRODUCT + 1, SKU, 0L))),
        AMOUNTS_VS_PRICING(Writer.PRICING, new CurrencyChange(USD, new Pricing(1300, null, Map.of(SKU, 0L, SKU + 1, 400L), Set.of())),
            List.of(List.of(SEEDED_PRODUCT, ID, 1300L), List.of(SEEDED_PRODUCT + 1, SKU, 0L), List.of(SEEDED_PRODUCT + 2, SKU + 1, 400L)));

        final Writer writer;
        final CurrencyChange change;
        /** 편집이 이겼을 때의 USD 행 — [가격행 아이디, 상품 · SKU 아이디, 금액]. 아이디가 같으면 그 자리에서 고친 것이다. */
        final List<List<Long>> afterEdit;

        Contest(Writer writer, CurrencyChange change, List<List<Long>> afterEdit) {
            this.writer = writer;
            this.change = change;
            this.afterEdit = afterEdit;
        }
    }

    static final long SEEDED_PRODUCT = 950_101L;
    static final List<List<Long>> SEEDED = List.of(List.of(SEEDED_PRODUCT, ID, 1237L), List.of(SEEDED_PRODUCT + 1, SKU, 0L), List.of(SEEDED_PRODUCT + 2, SKU + 1, 350L));

    static Stream<Arguments> contests() {
        return Stream.of(Contest.values()).flatMap(contest -> Stream.of(Arguments.of(contest, true), Arguments.of(contest, false)));
    }

    @ParameterizedTest(name = "{0} 편집이 먼저={1}")
    @MethodSource("contests")
    @DisplayName("저장된 USD 행의 삭제 · SKU 삭제 · 금액 수정과 legacy writer 의 경합 — 늦은 쪽은 409 이고 USD 행 수 · 아이디 · 금액은 이긴 쪽 결과 그대로다")
    void savedUsdRowsFollowTheWinner(Contest contest, boolean editFirst) throws Exception {
        tx.executeWithoutResult(s -> prices.insertAll(List.of(new ProductCurrencyPrice(SEEDED_PRODUCT, ID, Money.of(1237, USD), null)),
            List.of(new SkuCurrencyPrice(SEEDED_PRODUCT + 1, SKU, Money.of(0, USD)), new SkuCurrencyPrice(SEEDED_PRODUCT + 2, SKU + 1, Money.of(350, USD)))));
        assertThat(usdState()).isEqualTo(SEEDED);
        Callable<String> edit = () -> edit(contest.change);
        Callable<String> writer = () -> mutate(contest.writer);

        var outcome = editFirst ? race(edit, writer) : race(writer, edit);

        // 진 쪽은 모두 409 — 편집 · 가격은 PRODUCT_010, SKU 구조 writer 는 SKU_ADMIN_002
        String expectedLoser = !editFirst || contest.writer == Writer.PRICING ? "PRODUCT_010" : "SKU_ADMIN_002";
        assertThat(outcome.loser()).isEqualTo(expectedLoser);
        assertThat(version(ID)).isEqualTo(1);
        assertThat(usdState()).isEqualTo(editFirst ? contest.afterEdit : SEEDED);
    }

    /** 이 상품의 USD 행 — 상품 행 다음 SKU 행, 각각 아이디 순. */
    private List<List<Long>> usdState() {
        var state = new ArrayList<>(jdbc.query("select id, product_id, sale_price_amount from product.product_price "
            + "where product_id = ? and sale_price_currency = 'USD' order by id", (rs, i) -> List.of(rs.getLong(1), rs.getLong(2), rs.getLong(3)), ID));
        state.addAll(jdbc.query("select id, sku_id, additional_price_amount from product.sku_price where sku_id between ? and ? "
            + "and additional_price_currency = 'USD' order by id", (rs, i) -> List.of(rs.getLong(1), rs.getLong(2), rs.getLong(3)), ID + 30, ID + 99));
        return state;
    }

    /** 먼저 시작한 쪽이 기준통화 처리(prepare — 상품 행을 잡은 뒤)에서 멈춘 동안 두 번째를 보내고, 두 번째가 끝나지 않는지 본 뒤 첫 번째를 놓는다. */
    private RaceResult race(Callable<String> winner, Callable<String> loser) throws Exception {
        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        pauseFirstPrepare(held, release);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(winner);
            await(held);
            var second = executor.submit(loser);
            Thread.sleep(300);
            assertThat(second.isDone()).as("늦은 쪽은 상품 행 잠금을 기다린다").isFalse();
            release.countDown();
            assertThat(first.get(15, TimeUnit.SECONDS)).isEqualTo("OK");
            return new RaceResult(second.get(15, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
    }

    private void pauseFirstPrepare(CountDownLatch held, CountDownLatch release) {
        var first = new AtomicBoolean(true);
        // prepare 는 MANDATORY 라 Spring 프록시를 지나는 스텁 호출도 TX 안에서 한다
        tx.executeWithoutResult(s -> doAnswer(call -> {
            Object plan = call.callRealMethod();
            if (first.getAndSet(false)) {
                held.countDown();
                await(release);
            }
            return plan;
        }).when(coordinator).prepare(any(), any()));
    }

    private String edit(long usdSalePrice) {
        return edit(new CurrencyChange(USD, new Pricing(usdSalePrice, null, Map.of(SKU, 0L, SKU + 1, 350L), Set.of())));
    }

    private String edit(CurrencyChange change) {
        try {
            currencyPrices.updateCurrencyPrices(new ProductCurrencyPricesUpdateCommand(ID, 0, 99, List.of(change)));
            return "OK";
        } catch (ProductException exception) {
            return exception.getErrorCode().getCode();
        }
    }

    private String mutate(Writer writer) {
        try {
            switch (writer) {
                case PRICING -> products.updatePricing(new ProductPricingUpdateCommand(ID, 0, 99, Money.of(1500, KRW), null));
                case ADD -> skus.add(new SkuAddCommand(ID, 0, 99, List.of(new SkuAddCommand.NewOptionValue(ID + 10, "XL")),
                    List.of(new SkuAddCommand.NewSku(List.of("XL"), Money.of(50, KRW), ON_SALE, 100, null, null))));
                case BULK -> skus.replace(new SkuBulkUpdateCommand(ID, 0, 99, List.of(
                    new SkuBulkUpdateCommand.Item(SKU, Money.of(0, KRW), ON_SALE, 100, null),
                    new SkuBulkUpdateCommand.Item(SKU + 1, Money.of(700, KRW), ON_SALE, 100, null),
                    new SkuBulkUpdateCommand.Item(SKU + 2, Money.of(0, KRW), STOP_SELLING, 100, null))));
                case RETIRE -> skus.retireOptions(new OptionRetirementCommand(ID, 0, 99, Set.of(), Set.of(ID + 21)));
            }
            return "OK";
        } catch (ProductException exception) {
            return exception.getErrorCode().getCode();
        } catch (SkuAdminException exception) {
            return exception.getErrorCode().getCode();
        }
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        if (!latch.await(15, TimeUnit.SECONDS)) {
            throw new IllegalStateException("transaction barrier timed out");
        }
    }

    private record RaceResult(String loser) {
    }
}
