package com.commercefoundry;

import static com.commercefoundry.domainlayer.product.domain.model.SaleStatus.ON_SALE;
import static com.commercefoundry.domainlayer.product.domain.model.SaleStatus.STOP_SELLING;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.category.adapter.out.persistence.entity.CategoryEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductOptionGroupEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductOptionValueEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.SkuEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.StockEntity;
import com.commercefoundry.domainlayer.product.application.command.ProductCurrencyPricesUpdateCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductCurrencyPricesUpdateCommand.CurrencyChange;
import com.commercefoundry.domainlayer.product.application.command.ProductCurrencyPricesUpdateCommand.Pricing;
import com.commercefoundry.domainlayer.product.application.port.in.ProductCurrencyPriceAdminUseCase;
import com.commercefoundry.domainlayer.product.application.port.out.PriceBookRepositoryPort;
import com.commercefoundry.domainlayer.product.application.service.processor.LegacyPriceWriteProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductCurrencyPriceQueryProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.SkuInternalProcessor;
import com.commercefoundry.domainlayer.product.domain.model.LegacyPriceWritePlan;
import com.commercefoundry.domainlayer.product.domain.model.ProductCurrencyPrice;
import com.commercefoundry.domainlayer.product.domain.model.SkuCurrencyPrice;
import com.commercefoundry.global.properties.AdditionalCurrencyPricingProperties;
import com.commercefoundry.global.properties.PriceSourceProperties;
import com.commercefoundry.security.audit.AdminAuditLog;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.LongUnaryOperator;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * 어드민 추가 통화 가격 (#20 B2) — 실제 빈 구성(Controller → Facade → Processor → 어댑터 · H2)으로 HTTP 와 DB 를 왕복한다. 테스트 트랜잭션을 두지 않는다.
 * PostgreSQL 하위 클래스가 같은 시험과 동시 writer 경합을 운영 스키마에서 다시 돈다.
 *
 * <p>상품은 기준통화 가격행 없이 legacy 컬럼만 심는다 — LEGACY 모드에서 첫 편집이 다섯 writer 와 같이 기준행을 보완(REPAIR)하는지 본다.
 * KRW 회귀는 같은 모양의 쌍둥이 상품(USD 없음)에 FE 와 같은 본문을 보내 응답을 대조한다.
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:currency-price-admin;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
        + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS product",
    "additional-currency-pricing.admin-edit-enabled=true"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ProductCurrencyPriceAdminIntegrationTest {
    static final long CATEGORY = 940_000L;
    /** USD 를 편집하는 상품. 옵션 그룹 +10, 옵션 값 +20~22, SKU +30(판매중 0) · +31(판매중 500) · +32(판매 종료 0). */
    static final long ID = 940_100L;
    /** USD 가 없는 쌍둥이 — 같은 모양, 아이디만 +100 이다. 다른 상품 SKU 소속 시험에도 쓴다. */
    static final long TWIN = 940_200L;
    static final long DELETED = 940_300L;
    static final long SKU = ID + 30;
    static final List<Long> PRODUCTS = List.of(ID, TWIN, DELETED);
    static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired MockMvcTester mvc;
    @Autowired EntityManager em;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ProductCurrencyPriceAdminUseCase currencyPrices;
    @Autowired ProductCurrencyPriceQueryProcessor currencyPriceQueries;
    @Autowired ProductDetailProcessor productDetailProcessor;
    @Autowired SkuInternalProcessor skuInternalProcessor;
    @Autowired LegacyPriceWriteProcessor legacyPriceWriter;
    @MockitoSpyBean PriceBookRepositoryPort prices;
    TransactionTemplate tx;
    JdbcTemplate jdbc;

    @BeforeEach
    void seed() {
        tx = new TransactionTemplate(transactions);
        jdbc = new JdbcTemplate(dataSource);
        tx.executeWithoutResult(s -> {
            em.persist(CategoryEntity.builder().id(CATEGORY).name("통화 시험").visible(true).build());
            seedProduct(ID);
            seedProduct(TWIN);
            em.persist(ProductEntity.builder().id(DELETED).categoryId(CATEGORY).name("삭제 상품").visible(false).saleStatus(STOP_SELLING)
                .salePriceAmount(1000).salePriceCurrency(KRW).deletedAt(Instant.parse("2026-01-01T00:00:00Z")).createdByMemberId(99L).build());
        });
        clearInvocations(prices);
    }

    private void seedProduct(long id) {
        em.persist(ProductEntity.builder().id(id).categoryId(CATEGORY).name("통화 시험 상품").summary("요약").visible(true).saleStatus(ON_SALE)
            .salePriceAmount(1000).salePriceCurrency(KRW).createdByMemberId(99L).build());
        em.persist(ProductOptionGroupEntity.builder().id(id + 10).productId(id).name("size").displayOrder(0).build());
        for (int i = 0; i < 3; i++) {
            em.persist(ProductOptionValueEntity.builder().id(id + 20 + i).productId(id).optionGroupId(id + 10).name("size" + i).displayOrder(i).build());
        }
        long[] amounts = {0, 500, 0};
        for (int i = 0; i < 3; i++) {
            em.persist(SkuEntity.builder().id(id + 30 + i).productId(id).optionValueKey(String.valueOf(id + 20 + i))
                .additionalPriceAmount(amounts[i]).additionalPriceCurrency(KRW).saleStatus(i == 2 ? STOP_SELLING : ON_SALE).weightGrams(100).build());
            em.persist(StockEntity.builder().skuId(id + 30 + i).stockManaged(true).availableQuantity(5).build());
        }
    }

    @AfterEach
    void cleanup() {
        reset(prices);
        tx.executeWithoutResult(s -> {
            for (String entity : List.of("StockAdjustmentHistoryEntity", "StockEntity", "SkuPriceEntity")) {
                em.createQuery("delete from " + entity + " where skuId in (select id from SkuEntity where productId in :ids)")
                    .setParameter("ids", PRODUCTS).executeUpdate();
            }
            for (String entity : List.of("ProductPriceEntity", "SkuEntity", "ProductOptionValueEntity", "ProductOptionGroupEntity", "ProductCategoryEntity")) {
                em.createQuery("delete from " + entity + " where productId in :ids").setParameter("ids", PRODUCTS).executeUpdate();
            }
            em.createQuery("delete from ProductEntity where id in :ids").setParameter("ids", PRODUCTS).executeUpdate();
            em.createQuery("delete from CategoryEntity where id = :id").setParameter("id", CATEGORY).executeUpdate();
        });
    }

    @Test
    @DisplayName("조회 → 등록 → 병합 → 통화 삭제를 HTTP 로 왕복한다 — 기준행 보완, 키 없음=보존, null=삭제, 0=실제 0, 매 요청 버전 +1, 성공 감사 한 줄")
    void roundTripMergeAndDelete() {
        var empty = data(send(HttpMethod.GET, ID, null, MemberRole.STAFF));
        assertThat(empty).containsEntry("productId", String.valueOf(ID)).containsEntry("version", 0).containsEntry("baseCurrency", "KRW")
            .containsEntry("editableCurrencies", List.of("USD")).containsEntry("currencyPrices", List.of());

        ListAppender<ILoggingEvent> audit = captureAudit();
        try {
            var created = data(patch(ID, 0, "{\"USD\":{\"salePrice\":1237,\"listPrice\":1500,\"skuAdditionalAmounts\":{\"%d\":0,\"%d\":\"350\"}}}"
                .formatted(SKU, SKU + 1)));
            assertThat(created).containsEntry("version", 1);
            assertThat(created.get("currencyPrices")).isEqualTo(List.of(Map.of(
                "currency", "USD", "salePrice", money(1237), "listPrice", money(1500),
                "skus", List.of(sku(SKU, 0), sku(SKU + 1, 350), unregistered(SKU + 2)))));
            assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage)
                .containsExactly("action=PRODUCT_CURRENCY_PRICES_UPDATE actorMemberId=" + TestTokens.MEMBER_ID + " target=product:" + ID + " result=SUCCESS");
        } finally {
            detach(audit);
        }
        // LEGACY 는 빠진 기준통화 행을 legacy 값으로 보완한다(판매 종료 SKU 포함)
        assertThat(rows("select sale_price_currency, sale_price_amount, list_price_amount from product.product_price where product_id = ? order by sale_price_currency", ID))
            .containsExactly(Map.of("sale_price_currency", "KRW", "sale_price_amount", 1000L), Map.of("sale_price_currency", "USD", "sale_price_amount", 1237L,
                "list_price_amount", 1500L));
        assertThat(skuRows(KRW)).containsExactly(List.of(SKU, 0L), List.of(SKU + 1, 500L), List.of(SKU + 2, 0L));
        long keptRowId = skuRowId(SKU, USD);

        // 정가 생략 = 정가 없음, 키 없는 SKU(SKU) 보존, null 은 그 SKU 만 삭제, 새 키는 추가
        var merged = data(patch(ID, 1, "{\"USD\":{\"salePrice\":1299,\"skuAdditionalAmounts\":{\"%d\":null,\"%d\":100}}}".formatted(SKU + 1, SKU + 2)));
        assertThat(merged).containsEntry("version", 2);
        assertThat(merged.get("currencyPrices")).isEqualTo(List.of(Map.of(
            "currency", "USD", "salePrice", money(1299), "skus", List.of(sku(SKU, 0), unregistered(SKU + 1), sku(SKU + 2, 100))))
            .stream().map(ProductCurrencyPriceAdminIntegrationTest::withNullListPrice).toList());
        assertThat(skuRowId(SKU, USD)).as("보존된 행은 아이디가 그대로다").isEqualTo(keptRowId);

        // SKU 맵 생략 = SKU 집합 보존
        assertThat(data(patch(ID, 2, "{\"USD\":{\"salePrice\":1299,\"listPrice\":1400}}"))).containsEntry("version", 3);
        assertThat(skuRows(USD)).containsExactly(List.of(SKU, 0L), List.of(SKU + 2, 100L));

        var removed = data(patch(ID, 3, "{\"USD\":null}"));
        assertThat(removed).containsEntry("version", 4).containsEntry("currencyPrices", List.of());
        assertThat(skuRows(USD)).isEmpty();
        assertThat(skuRows(KRW)).hasSize(3);
        // 없는 통화의 null 도 유효한 요청이라 버전이 오른다
        assertThat(data(patch(ID, 4, "{\"USD\":null}"))).containsEntry("version", 5);
        assertThat(version(ID)).isEqualTo(5);
    }

    @Test
    @DisplayName("거절은 버전과 가격행을 바꾸지 않는다 — 002 · 003 · 004 · 005 · PRODUCT_010 · PRODUCT_001 · PRODUCT_100, 실패 감사 줄")
    void rejectionsLeaveEverythingUnchanged() {
        patch(ID, 0, "{\"USD\":{\"salePrice\":1237,\"skuAdditionalAmounts\":{\"%d\":0,\"%d\":350}}}".formatted(SKU, SKU + 1));
        var before = priceRows();

        // 업무 거절은 CAS 앞(002) · 버전 대조(PRODUCT_010) 모두 요청마다 FAILURE 감사 한 줄이다
        ListAppender<ILoggingEvent> audit = captureAudit();
        try {
            assertError(patch(ID, 1, "{\"KRW\":null}"), HttpStatus.BAD_REQUEST, "PRODUCT_PRICE_002");
            assertError(patch(ID, 0, "{\"USD\":null}"), HttpStatus.CONFLICT, "PRODUCT_010");
            String failure = "action=PRODUCT_CURRENCY_PRICES_UPDATE actorMemberId=" + TestTokens.MEMBER_ID + " target=product:" + ID + " result=FAILURE";
            assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly(failure, failure);
        } finally {
            detach(audit);
        }
        assertError(patch(ID, 1, "{\"KRW\":{\"salePrice\":900,\"skuAdditionalAmounts\":{\"%d\":0}}}".formatted(SKU)), HttpStatus.BAD_REQUEST, "PRODUCT_PRICE_002");
        assertError(patch(ID, 1, "{\"USD\":{\"salePrice\":1237,\"skuAdditionalAmounts\":{\"%d\":0}}}".formatted(TWIN + 30)), HttpStatus.BAD_REQUEST,
            "PRODUCT_PRICE_003");
        assertError(patch(ID, 1, "{\"USD\":{\"salePrice\":1237,\"skuAdditionalAmounts\":{\"999999\":null}}}"), HttpStatus.BAD_REQUEST, "PRODUCT_PRICE_003");
        assertError(patch(ID, 1, "{\"USD\":{\"salePrice\":1237,\"skuAdditionalAmounts\":{\"%d\":null,\"%d\":null}}}".formatted(SKU, SKU + 1)),
            HttpStatus.BAD_REQUEST, "PRODUCT_PRICE_004");
        assertError(patch(ID, 1, "{\"USD\":{\"salePrice\":1237,\"listPrice\":1237}}"), HttpStatus.BAD_REQUEST, "PRODUCT_PRICE_005");
        assertError(patch(ID, 1, "{\"USD\":{\"salePrice\":1237,\"skuAdditionalAmounts\":{\"%d\":10}}}".formatted(SKU)), HttpStatus.BAD_REQUEST,
            "PRODUCT_PRICE_005");
        assertError(patch(ID, 1, "{\"JPY\":null}"), HttpStatus.BAD_REQUEST, "PRODUCT_100");
        assertError(patch(ID, 1, "{\"USD\":{\"salePrice\":12.37}}"), HttpStatus.BAD_REQUEST, "PRODUCT_100");
        assertError(patch(ID, 1, "{\"USD\":{\"salePrice\":\"12.37\"}}"), HttpStatus.BAD_REQUEST, "PRODUCT_100");
        assertError(patch(DELETED, 0, "{\"USD\":null}"), HttpStatus.NOT_FOUND, "PRODUCT_001");
        assertError(patch(999_999L, 0, "{\"USD\":null}"), HttpStatus.NOT_FOUND, "PRODUCT_001");
        assertError(send(HttpMethod.GET, DELETED, null, MemberRole.ADMIN), HttpStatus.NOT_FOUND, "PRODUCT_001");

        assertThat(version(ID)).isEqualTo(1);
        assertThat(priceRows()).isEqualTo(before);
        assertThat(version(TWIN)).isZero();
    }

    @Test
    @DisplayName("삭제를 flush 한 뒤 추가에서 실패하면 기준행 보완 · 삭제 · 버전을 전부 롤백하고 실패 감사를 남긴다")
    void failureAfterDeleteFlushRollsBackEverything() {
        // 기준행 없이 USD 행만 있는 이행 전 상품 — 실패한 요청이 보완 INSERT 와 USD DELETE 를 모두 flush 한 뒤 깨진다
        tx.executeWithoutResult(s -> prices.insertAll(List.of(new ProductCurrencyPrice(950_001L, ID, Money.of(1237, USD), null)),
            List.of(new SkuCurrencyPrice(950_002L, SKU, Money.of(0, USD)), new SkuCurrencyPrice(950_003L, SKU + 1, Money.of(350, USD)))));
        var before = priceRows();
        var failure = new IllegalStateException("injected after delete flush");
        tx.executeWithoutResult(s -> doAnswer(call -> {
            List<SkuCurrencyPrice> inserted = call.getArgument(1);
            if (inserted.stream().noneMatch(row -> row.additionalPrice().currency() == USD)) {
                return call.callRealMethod();
            }
            // 같은 TX 에서 기준행 보완과 USD 삭제가 이미 DB 에 나갔다
            assertThat(prices.findProductPrices(List.of(ID))).extracting(row -> row.salePrice().currency()).containsExactly(KRW, USD);
            assertThat(prices.findSkuPrices(List.of(SKU + 1))).extracting(row -> row.additionalPrice().currency()).containsExactly(KRW);
            throw failure;
        }).when(prices).insertAll(any(), any()));

        ListAppender<ILoggingEvent> audit = captureAudit();
        try {
            assertThatThrownBy(() -> currencyPrices.updateCurrencyPrices(new ProductCurrencyPricesUpdateCommand(ID, 0, 99, List.of(
                new CurrencyChange(USD, new Pricing(1237, null, Map.of(SKU + 2, 100L), Set.of(SKU + 1))))))).isSameAs(failure);
            assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage)
                .containsExactly("action=PRODUCT_CURRENCY_PRICES_UPDATE actorMemberId=99 target=product:" + ID + " result=FAILURE");
        } finally {
            detach(audit);
        }
        assertThat(version(ID)).isZero();
        assertThat(priceRows()).isEqualTo(before).hasSize(3);
    }

    @Test
    @DisplayName("KRW 회귀 — USD 편집 전후 어드민 상세 · 고객 상세 · 고객 목록 · internal SKU 가 같고, FE 모양의 가격 · SKU · 옵션 · SKU 추가 응답이 "
        + "USD 없는 쌍둥이와 같으며 USD 행은 보존된다")
    void krwFlowsAreUnchangedByAdditionalCurrency() {
        var adminBefore = normalized(adminDetail(ID), id -> id, true);
        var customerBefore = normalized(publicDetail(ID), id -> id, false);
        var internalBefore = normalized(internalSkus(ID), id -> id, false);
        var listBefore = normalized(listItem(ID), id -> id, false);

        patch(ID, 0, "{\"USD\":{\"salePrice\":1237,\"listPrice\":1500,\"skuAdditionalAmounts\":{\"%d\":0,\"%d\":350}}}".formatted(SKU, SKU + 1));
        tx.executeWithoutResult(s -> em.createQuery("update ProductEntity set version = 1 where id = :id").setParameter("id", TWIN).executeUpdate());
        var usdRows = usdRows();
        assertThat(usdRows).hasSize(3);

        assertThat(normalized(adminDetail(ID), id -> id, true)).isEqualTo(adminBefore);
        assertThat(normalized(publicDetail(ID), id -> id, false)).isEqualTo(customerBefore);
        assertThat(normalized(internalSkus(ID), id -> id, false)).isEqualTo(internalBefore);
        assertThat(normalized(listItem(ID), id -> id, false)).isEqualTo(listBefore);

        LongUnaryOperator twinToMain = id -> id >= TWIN && id < TWIN + 100 ? id - (TWIN - ID) : id;
        List<String> requests = List.of(
            "PUT /pricing {\"version\":1,\"salePrice\":{\"amount\":1200,\"currency\":\"KRW\"},\"listPrice\":{\"amount\":1500,\"currency\":\"KRW\"}}",
            "PUT /skus {\"version\":2,\"skus\":["
                + "{\"skuId\":\"{P30}\",\"saleStatus\":\"ON_SALE\",\"additionalPrice\":{\"amount\":0,\"currency\":\"KRW\"},\"weightGrams\":100,\"hsCode\":null},"
                + "{\"skuId\":\"{P31}\",\"saleStatus\":\"ON_SALE\",\"additionalPrice\":{\"amount\":700,\"currency\":\"KRW\"},\"weightGrams\":120,\"hsCode\":\"6211.42\"},"
                + "{\"skuId\":\"{P32}\",\"saleStatus\":\"STOP_SELLING\",\"additionalPrice\":{\"amount\":0,\"currency\":\"KRW\"},\"weightGrams\":null,\"hsCode\":null}]}",
            "PUT /options {\"version\":3,\"optionGroups\":[{\"optionGroupId\":\"{P10}\",\"name\":\"사이즈\",\"nameEn\":\"Size\",\"values\":["
                + "{\"optionValueId\":\"{P20}\",\"name\":\"S\",\"nameEn\":\"S\"},{\"optionValueId\":\"{P21}\",\"name\":\"M\"},{\"optionValueId\":\"{P22}\",\"name\":\"L\"}]}]}",
            "POST /skus {\"version\":4,\"newOptionValues\":[{\"optionGroupId\":\"{P10}\",\"name\":\"XL\"}],\"skus\":[{\"optionValues\":[\"XL\"],"
                + "\"additionalPrice\":{\"amount\":300,\"currency\":\"KRW\"},\"saleStatus\":\"ON_SALE\",\"weightGrams\":130,"
                + "\"initialStock\":{\"stockManaged\":true,\"quantity\":4}}]}");
        for (String request : requests) {
            String method = request.substring(0, request.indexOf(' '));
            String suffix = request.substring(method.length() + 1, request.indexOf(' ', method.length() + 1));
            String body = request.substring(method.length() + suffix.length() + 2);
            var main = write(HttpMethod.valueOf(method), ID, suffix, body);
            var twin = write(HttpMethod.valueOf(method), TWIN, suffix, body);
            assertThat(main.getResponse().getStatus()).as(request).isEqualTo(twin.getResponse().getStatus()).isBetween(200, 201);
            assertThat(normalized(data(main), id -> id, false)).as(request).isEqualTo(normalized(data(twin), twinToMain, false));
            assertThat(usdRows()).as("USD 행 아이디 · 금액 · 생성 시각 보존 — " + request).isEqualTo(usdRows);
        }
        assertThat(normalized(publicDetail(ID), id -> id, false)).isEqualTo(normalized(publicDetail(TWIN), twinToMain, false));
        assertThat(normalized(internalSkus(ID), id -> id, false)).isEqualTo(normalized(internalSkus(TWIN), twinToMain, false));
        assertThat(normalized(listItem(ID), id -> id, false)).isEqualTo(normalized(listItem(TWIN), twinToMain, false));

        // 새 SKU 는 USD 미등록으로 보이고, 기존 USD 등록은 그대로다
        var currency = data(send(HttpMethod.GET, ID, null, MemberRole.MANAGER));
        assertThat(currency).containsEntry("version", 5);
        @SuppressWarnings("unchecked")
        var usd = ((List<Map<String, Object>>) currency.get("currencyPrices")).getFirst();
        assertThat(usd).containsEntry("salePrice", money(1237)).containsEntry("listPrice", money(1500));
        @SuppressWarnings("unchecked")
        var skus = (List<Map<String, Object>>) usd.get("skus");
        assertThat(skus).hasSize(4);
        assertThat(skus.subList(0, 3)).containsExactly(sku(SKU, 0), sku(SKU + 1, 350), unregistered(SKU + 2));
        assertThat(skus.get(3)).containsEntry("registered", false).containsEntry("additionalPrice", null);
    }

    @Test
    @DisplayName("USD 저장 뒤 USD 추가금 0 인 마지막 판매중 SKU 를 멈추는 PUT /skus · 옵션 은퇴는 플래그와 무관하게 이 상품만 400 SKU_ADMIN_004 이고 쌍둥이는 200 이다 "
        + "— 꺼져 있으면 PATCH 로 풀 수 없고, 켠 뒤 USD 를 고치면 통과한다")
    void stoppingTheLastUsdZeroSkuIsRefusedRegardlessOfTheFlag() {
        patch(ID, 0, "{\"USD\":{\"salePrice\":1237,\"skuAdditionalAmounts\":{\"%d\":0,\"%d\":350}}}".formatted(SKU, SKU + 1));
        // SKU(USD 0) 판매 중지 · SKU+2(USD 미등록, KRW 0) 판매 — KRW 는 규칙을 지키고 USD 판매중 지원 집합은 {SKU+1: 350} 만 남는다
        String retireZero = "{\"version\":%d,\"optionValueIds\":[\"{P20}\"]}";
        withAdminEdit(false, () -> {
            assertError(send(HttpMethod.GET, ID, null, MemberRole.ADMIN), HttpStatus.CONFLICT, "PRODUCT_PRICE_001");
            assertError(write(HttpMethod.PUT, ID, "/skus", skusBody(1, "STOP_SELLING", "ON_SALE", "ON_SALE")), HttpStatus.BAD_REQUEST, "SKU_ADMIN_004");
            assertThat(write(HttpMethod.PUT, TWIN, "/skus", skusBody(0, "STOP_SELLING", "ON_SALE", "ON_SALE")).getResponse().getStatus()).isEqualTo(200);

            // 옵션 은퇴도 같다 — 세 SKU 를 모두 판매중으로 둔 뒤 SKU 의 옵션 값을 은퇴한다
            assertThat(write(HttpMethod.PUT, ID, "/skus", skusBody(1, "ON_SALE", "ON_SALE", "ON_SALE")).getResponse().getStatus()).isEqualTo(200);
            assertError(write(HttpMethod.POST, ID, "/option-retirements", retireZero.formatted(2)), HttpStatus.BAD_REQUEST, "SKU_ADMIN_004");
            assertThat(write(HttpMethod.POST, TWIN, "/option-retirements", retireZero.formatted(1)).getResponse().getStatus()).isEqualTo(200);

            // 꺼져 있으면 USD 를 고치거나 지울 길이 없다
            assertError(patch(ID, 2, "{\"USD\":null}"), HttpStatus.CONFLICT, "PRODUCT_PRICE_001");
        });
        assertThat(version(ID)).isEqualTo(2);
        assertThat(skuRows(USD)).containsExactly(List.of(SKU, 0L), List.of(SKU + 1, 350L));

        // 켠 뒤 다른 판매중 SKU 의 USD 추가금을 0 으로 고치면 같은 은퇴가 통과한다
        assertThat(data(patch(ID, 2, "{\"USD\":{\"salePrice\":1237,\"skuAdditionalAmounts\":{\"%d\":0}}}".formatted(SKU + 1)))).containsEntry("version", 3);
        assertThat(write(HttpMethod.POST, ID, "/option-retirements", retireZero.formatted(3)).getResponse().getStatus()).isEqualTo(200);
        assertThat(skuRows(USD)).as("은퇴는 가격행을 지우지 않는다").containsExactly(List.of(SKU, 0L), List.of(SKU + 1, 0L));
    }

    @Test
    @DisplayName("PRICE_BOOK 모드 — 기준행이 있는 상품의 USD 편집은 성공하고 고객 상세 · internal SKU 응답은 편집 전후가 같다. 기준행이 없는 상품은 보완하지 않고 거절한다")
    void priceBookModeEditKeepsReaderResponses() {
        tx.executeWithoutResult(s -> prices.insertAll(List.of(new ProductCurrencyPrice(950_201L, ID, Money.of(1000, KRW), null)),
            List.of(new SkuCurrencyPrice(950_202L, SKU, Money.of(0, KRW)), new SkuCurrencyPrice(950_203L, SKU + 1, Money.of(500, KRW)),
                new SkuCurrencyPrice(950_204L, SKU + 2, Money.of(0, KRW)))));
        var baseRows = currencyRows("KRW");

        inPriceBookMode(() -> {
            var customerBefore = normalized(publicDetail(ID), id -> id, false);
            var internalBefore = normalized(internalSkus(ID), id -> id, false);

            var edited = data(patch(ID, 0, "{\"USD\":{\"salePrice\":1237,\"listPrice\":1500,\"skuAdditionalAmounts\":{\"%d\":0,\"%d\":350}}}"
                .formatted(SKU, SKU + 1)));
            assertThat(edited).containsEntry("version", 1);
            assertThat(normalized(publicDetail(ID), id -> id, false)).isEqualTo(customerBefore);
            assertThat(normalized(internalSkus(ID), id -> id, false)).isEqualTo(internalBefore);

            // PRICE_BOOK 은 기준행 누락을 보완하지 않는다 — 다섯 writer 와 같이 거절하고 전부 롤백한다
            assertThatThrownBy(() -> currencyPrices.updateCurrencyPrices(new ProductCurrencyPricesUpdateCommand(TWIN, 0, 99, List.of(new CurrencyChange(USD, null)))))
                .isInstanceOf(LegacyPriceWritePlan.BaseRowMissingException.class);
        });
        assertThat(currencyRows("KRW")).as("기준행은 아이디 · 금액 · 시각 그대로").isEqualTo(baseRows);
        assertThat(skuRows(USD)).containsExactly(List.of(SKU, 0L), List.of(SKU + 1, 350L));
        assertThat(version(TWIN)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from product.product_price where product_id = ?", Long.class, TWIN)).isZero();
    }

    // --- HTTP ---

    MvcTestResult patch(long productId, long version, String currencyPrices) {
        return send(HttpMethod.PATCH, productId, "{\"version\":%d,\"currencyPrices\":%s}".formatted(version, currencyPrices), MemberRole.ADMIN);
    }

    MvcTestResult send(HttpMethod method, long productId, String body, MemberRole role) {
        var request = mvc.method(method).uri("/api/v1/admin/products/" + productId + "/currency-prices").header(HttpHeaders.AUTHORIZATION, bearer(role));
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return request.exchange();
    }

    Map<String, Object> adminDetail(long productId) {
        return data(mvc.get().uri("/api/v1/admin/products/" + productId).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.ADMIN)).exchange());
    }

    MvcTestResult write(HttpMethod method, long productId, String suffix, String body) {
        String resolved = body;
        for (int offset : new int[] {10, 20, 21, 22, 30, 31, 32}) {
            resolved = resolved.replace("{P" + offset + "}", String.valueOf(productId + offset));
        }
        return mvc.method(method).uri("/api/v1/admin/products/" + productId + suffix).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.ADMIN))
            .contentType(MediaType.APPLICATION_JSON).content(resolved).exchange();
    }

    Map<String, Object> publicDetail(long productId) {
        return data(mvc.get().uri("/api/v1/products/" + productId).exchange());
    }

    /** 고객 목록(노출 상품 전체, 한 페이지)에서 그 상품의 항목. */
    @SuppressWarnings("unchecked")
    Map<String, Object> listItem(long productId) {
        var contents = (List<Map<String, Object>>) data(mvc.get().uri("/api/v1/products").param("size", "100").exchange()).get("contents");
        return contents.stream().filter(item -> String.valueOf(productId).equals(item.get("productId"))).findFirst().orElseThrow();
    }

    /** FE 모양의 {@code PUT /skus} 본문 — KRW 추가금(0 · 500 · 0) · 무게는 심은 값 그대로, 판매 상태만 바꾼다. */
    static String skusBody(long version, String... saleStatuses) {
        long[] amounts = {0, 500, 0};
        var skus = new ArrayList<String>();
        for (int i = 0; i < saleStatuses.length; i++) {
            skus.add("{\"skuId\":\"{P3%d}\",\"saleStatus\":\"%s\",\"additionalPrice\":{\"amount\":%d,\"currency\":\"KRW\"},\"weightGrams\":100,\"hsCode\":null}"
                .formatted(i, saleStatuses[i], amounts[i]));
        }
        return "{\"version\":" + version + ",\"skus\":[" + String.join(",", skus) + "]}";
    }

    Map<String, Object> internalSkus(long productId) {
        return data(mvc.get().uri("/internal/v1/skus?ids=%d,%d,%d".formatted(productId + 30, productId + 31, productId + 32))
            .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer("order-service", "product-service")).exchange());
    }

    static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> data(MvcTestResult result) {
        assertThat(result.getResponse().getStatus()).as(() -> new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8))
            .isBetween(200, 201);
        return (Map<String, Object>) JSON.readValue(result.getResponse().getContentAsByteArray(), Map.class).get("dataBody");
    }

    static void assertError(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
    }

    /**
     * 비교용 정규형 — 키 순서를 없애고, 수정 · 생성 시각을 빼고, {@code mapping} 으로 쌍둥이 아이디를 본 상품 아이디로 옮기고, 요청마다 새로 발급한
     * Snowflake 아이디(15자리 이상)는 자리표시로 바꾼다. {@code withoutVersion} 이면 버전도 뺀다.
     */
    @SuppressWarnings("unchecked")
    static Object normalized(Object node, LongUnaryOperator mapping, boolean withoutVersion) {
        if (node instanceof Map<?, ?> map) {
            var result = new TreeMap<String, Object>();
            map.forEach((key, value) -> {
                if (!Set.of("createdAt", "updatedAt").contains(key) && !(withoutVersion && "version".equals(key))) {
                    result.put((String) key, normalized(value, mapping, withoutVersion));
                }
            });
            return result;
        }
        if (node instanceof List<?> list) {
            var result = new ArrayList<>();
            list.forEach(value -> result.add(normalized(value, mapping, withoutVersion)));
            return result;
        }
        if (node instanceof String text && text.matches("[0-9]{1,19}")) {
            return text.length() >= 15 ? "<snowflake>" : String.valueOf(mapping.applyAsLong(Long.parseLong(text)));
        }
        if (node instanceof Number number && !(node instanceof Double)) {
            return mapping.applyAsLong(number.longValue());
        }
        return node;
    }

    // --- DB ---

    long version(long productId) {
        return jdbc.queryForObject("select version from product.product where id = ?", Long.class, productId);
    }

    List<Map<String, Object>> rows(String sql, Object... args) {
        var result = new ArrayList<Map<String, Object>>();
        for (var row : jdbc.queryForList(sql, args)) {
            var copy = new TreeMap<String, Object>();
            row.forEach((key, value) -> {
                if (value != null) {
                    copy.put(key.toLowerCase(), value instanceof Number number && !(value instanceof Double) ? (Object) number.longValue() : value);
                }
            });
            result.add(copy);
        }
        return result;
    }

    List<List<Long>> skuRows(CurrencyCode currency) {
        return jdbc.query("select sku_id, additional_price_amount from product.sku_price where sku_id between ? and ? and additional_price_currency = ? order by sku_id",
            (rs, i) -> List.of(rs.getLong(1), rs.getLong(2)), ID + 30, ID + 99, currency.name());
    }

    long skuRowId(long skuId, CurrencyCode currency) {
        return jdbc.queryForObject("select id from product.sku_price where sku_id = ? and additional_price_currency = ?", Long.class, skuId, currency.name());
    }

    /** 이 상품의 모든 가격행 원문(아이디 · 금액 · 통화 · 생성 · 수정 시각). */
    List<Map<String, Object>> priceRows() {
        var all = new ArrayList<>(rows("select * from product.product_price where product_id = ? order by id", ID));
        all.addAll(rows("select * from product.sku_price where sku_id in (select id from product.sku where product_id = ?) order by id", ID));
        return all;
    }

    List<Map<String, Object>> usdRows() {
        return currencyRows("USD");
    }

    /** 이 상품의 한 통화 가격행 원문(아이디 · 금액 · 생성 · 수정 시각). */
    List<Map<String, Object>> currencyRows(String currency) {
        var all = new ArrayList<>(rows("select * from product.product_price where product_id = ? and sale_price_currency = ? order by id", ID, currency));
        all.addAll(rows("select * from product.sku_price where sku_id in (select id from product.sku where product_id = ?) "
            + "and additional_price_currency = ? order by id", ID, currency));
        return all;
    }

    // --- 싱글턴 설정 잠깐 바꾸기 (컨텍스트를 새로 만들지 않는다 — 테스트 힙이 한계다) ---

    /** 플래그만 잠깐 바꾼다. 플래그를 읽는 곳은 조회 Processor 하나다. */
    void withAdminEdit(boolean enabled, Runnable call) {
        swap(List.of(currencyPriceQueries), "properties", new AdditionalCurrencyPricingProperties(enabled), call);
    }

    /** 가격 원천 모드를 쓰는 세 싱글턴(고객 상세 · internal SKU reader, 기준통화 writer 조율기)을 잠깐 PRICE_BOOK 으로 둔다. */
    void inPriceBookMode(Runnable call) {
        swap(List.of(productDetailProcessor, skuInternalProcessor, legacyPriceWriter), "priceSourceProperties",
            new PriceSourceProperties(PriceSourceProperties.Mode.PRICE_BOOK), call);
    }

    private static void swap(List<Object> beans, String field, Object value, Runnable call) {
        var targets = beans.stream().map(AopTestUtils::getUltimateTargetObject).toList();
        var originals = new ArrayList<>();
        for (Object target : targets) {
            assertThat(AopUtils.isAopProxy(target)).isFalse();
            originals.add(ReflectionTestUtils.getField(target, field));
            ReflectionTestUtils.setField(target, field, value);
        }
        try {
            call.run();
        } finally {
            for (int i = 0; i < targets.size(); i++) {
                ReflectionTestUtils.setField(targets.get(i), field, originals.get(i));
            }
        }
    }

    // --- 기대값 · 감사 ---

    static Map<String, Object> money(long amount) {
        return Map.of("amount", (int) amount, "currency", "USD");
    }

    static Map<String, Object> sku(long skuId, long amount) {
        return Map.of("skuId", String.valueOf(skuId), "registered", true, "additionalPrice", money(amount));
    }

    static Map<String, Object> unregistered(long skuId) {
        var map = new java.util.HashMap<String, Object>();
        map.put("skuId", String.valueOf(skuId));
        map.put("registered", false);
        map.put("additionalPrice", null);
        return map;
    }

    static Map<String, Object> withNullListPrice(Map<String, Object> currencyPrice) {
        var map = new java.util.HashMap<>(currencyPrice);
        map.put("listPrice", null);
        return map;
    }

    static ListAppender<ILoggingEvent> captureAudit() {
        ListAppender<ILoggingEvent> audit = new ListAppender<>();
        audit.start();
        ((Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME)).addAppender(audit);
        return audit;
    }

    static void detach(ListAppender<ILoggingEvent> audit) {
        ((Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME)).detachAppender(audit);
    }
}
