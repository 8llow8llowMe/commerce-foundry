package com.commercefoundry;

import static com.commercefoundry.domainlayer.product.domain.model.SaleStatus.ON_SALE;
import static com.commercefoundry.domainlayer.product.domain.model.SaleStatus.STOP_SELLING;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.category.adapter.out.persistence.entity.CategoryEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductOptionGroupEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductOptionValueEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.SkuEntity;
import com.commercefoundry.domainlayer.product.application.port.out.PriceBookRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.SkuRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.PriceBook;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.domain.model.ProductCurrencyPrice;
import com.commercefoundry.domainlayer.product.domain.model.Sku;
import com.commercefoundry.domainlayer.product.domain.model.SkuCurrencyPrice;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import jakarta.persistence.EntityManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:admin-usd-price-boundary;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
    + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS product")
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AdminUsdPriceBookBoundaryIntegrationTest {
    private static final long CATEGORY = 28_400L;
    private static final long PRODUCT = 28_401L;
    private static final long ON_SALE_SKU = 28_402L;
    private static final long STOPPED_SKU = 28_403L;
    private static final long BASE_ONLY_SKU = 28_404L;
    private static final long BASE_PRODUCT_PRICE = 28_410L;
    private static final long BASE_ON_SALE_PRICE = 28_411L;
    private static final long BASE_STOPPED_PRICE = 28_412L;
    private static final long BASE_ONLY_PRICE = 28_413L;
    private static final long USD_PRODUCT_PRICE = 28_420L;
    private static final long USD_ON_SALE_PRICE = 28_421L;
    private static final long USD_STOPPED_PRICE = 28_422L;
    private static final long OPTION_GROUP = 28_430L;
    private static final long FIRST_OPTION = 28_440L;
    private static final List<Long> SKU_IDS = List.of(ON_SALE_SKU, STOPPED_SKU, BASE_ONLY_SKU);
    private static final String DETAIL = "/api/v1/admin/products/" + PRODUCT;

    @Autowired MockMvcTester mvc;
    @Autowired EntityManager em;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ProductRepositoryPort products;
    @Autowired SkuRepositoryPort skus;
    @Autowired PriceBookRepositoryPort prices;
    private TransactionTemplate tx;

    @BeforeEach
    void prepareTransaction() {
        tx = new TransactionTemplate(transactions);
    }

    @AfterEach
    void clearFixture() {
        tx.executeWithoutResult(s -> {
            em.createQuery("delete from SkuPriceEntity where skuId in :ids").setParameter("ids", SKU_IDS).executeUpdate();
            em.createQuery("delete from ProductPriceEntity where productId = :id").setParameter("id", PRODUCT).executeUpdate();
            em.createQuery("delete from SkuEntity where productId = :id").setParameter("id", PRODUCT).executeUpdate();
            em.createQuery("delete from ProductOptionValueEntity where productId = :id").setParameter("id", PRODUCT).executeUpdate();
            em.createQuery("delete from ProductOptionGroupEntity where productId = :id").setParameter("id", PRODUCT).executeUpdate();
            em.createQuery("delete from ProductEntity where id = :id").setParameter("id", PRODUCT).executeUpdate();
            em.createQuery("delete from CategoryEntity where id = :id").setParameter("id", CATEGORY).executeUpdate();
        });
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"MANAGER", "STAFF"})
    void catalogReadAuthorityDoesNotGrantEitherExistingUsdWrite(MemberRole role) {
        seed(USD);
        var before = readStoredPrices();
        assertDetail(read(role), 0, 1_200, USD);
        SecurityEnvelopeAssertions.assertEnvelope(writePricing(role, 0, 1_700, USD).getResponse(), SecurityErrorCode.FORBIDDEN);
        SecurityEnvelopeAssertions.assertEnvelope(writeSkus(role, 0, 350, USD).getResponse(), SecurityErrorCode.FORBIDDEN);
        assertThat(readStoredPrices()).isEqualTo(before);
    }

    @Test
    void anonymousAndCustomerCannotReadOrWriteExistingUsdPrices() {
        seed(USD);
        var before = readStoredPrices();
        SecurityEnvelopeAssertions.assertEnvelope(read(null).getResponse(), SecurityErrorCode.UNAUTHORIZED);
        SecurityEnvelopeAssertions.assertEnvelope(writePricing(null, 0, 1_700, USD).getResponse(), SecurityErrorCode.UNAUTHORIZED);
        SecurityEnvelopeAssertions.assertEnvelope(writeSkus(null, 0, 350, USD).getResponse(), SecurityErrorCode.UNAUTHORIZED);
        SecurityEnvelopeAssertions.assertEnvelope(read(MemberRole.CUSTOMER).getResponse(), SecurityErrorCode.FORBIDDEN);
        SecurityEnvelopeAssertions.assertEnvelope(writePricing(MemberRole.CUSTOMER, 0, 1_700, USD).getResponse(), SecurityErrorCode.FORBIDDEN);
        SecurityEnvelopeAssertions.assertEnvelope(writeSkus(MemberRole.CUSTOMER, 0, 350, USD).getResponse(), SecurityErrorCode.FORBIDDEN);
        assertThat(readStoredPrices()).isEqualTo(before);
    }

    @Test
    void existingUsdBaseWritersShareVersionAndRoundTripCommittedPrices() {
        seed(USD);
        assertDetail(writePricing(MemberRole.OWNER, 0, 1_700, USD), 1, 1_700, USD);
        assertThat(writeSkus(MemberRole.ADMIN, 0, 350, USD)).hasStatus(HttpStatus.CONFLICT).bodyJson()
            .extractingPath("$.dataHeader.resultCode").isEqualTo("SKU_ADMIN_002");
        assertDetail(writeSkus(MemberRole.ADMIN, 1, 350, USD), 2, 1_700, USD);
        var saved = read(MemberRole.MANAGER);
        assertDetail(saved, 2, 1_700, USD);
        assertThat(saved).bodyJson().extractingPath("$.dataBody.skus[1].additionalPrice.amount").isEqualTo(350);

        var storage = readStoredPrices();
        assertThat(storage.version()).isEqualTo(2);
        assertThat(storage.book().baseCurrency()).isEqualTo(USD);
        assertThat(storage.book().productPrices()).containsExactly(productPrice(BASE_PRODUCT_PRICE, 1_700, USD));
        assertThat(storage.book().skuPrices()).containsExactly(skuPrice(BASE_ON_SALE_PRICE, ON_SALE_SKU, 0, USD),
            skuPrice(BASE_STOPPED_PRICE, STOPPED_SKU, 350, USD), skuPrice(BASE_ONLY_PRICE, BASE_ONLY_SKU, 0, USD));
    }

    @Test
    void existingEditorsRejectAdditionalUsdAndDetailStillReadsTheKrwBase() {
        seed(KRW);
        var before = readStoredPrices();
        assertThat(writePricing(MemberRole.ADMIN, 0, 1_700, USD)).hasStatus(HttpStatus.BAD_REQUEST).bodyJson()
            .extractingPath("$.dataHeader.resultCode").isEqualTo("PRODUCT_016");
        assertThat(writeSkus(MemberRole.ADMIN, 0, 350, USD)).hasStatus(HttpStatus.BAD_REQUEST).bodyJson()
            .extractingPath("$.dataHeader.resultCode").isEqualTo("SKU_ADMIN_004");

        assertDetail(read(MemberRole.STAFF), 0, 39_000, KRW);
        assertThat(readStoredPrices()).isEqualTo(before);
    }

    @Test
    void priceRowUpdateWithParentVersionPreservesBaseAndRejectsStaleLegacyEdit() {
        seed(KRW);
        var before = readStoredPrices();
        // 이 트랜잭션은 새 어드민 정책 없이 기존 포트의 조합을 검증하는 시험 전용 호출자다.
        tx.executeWithoutResult(s -> {
            products.bumpVersion(PRODUCT, before.version());
            prices.updateAll(List.of(productPrice(USD_PRODUCT_PRICE, 1_700, USD)),
                List.of(skuPrice(USD_STOPPED_PRICE, STOPPED_SKU, 350, USD)));
        });
        assertThat(writePricing(MemberRole.ADMIN, before.version(), 43_000, KRW)).hasStatus(HttpStatus.CONFLICT).bodyJson()
            .extractingPath("$.dataHeader.resultCode").isEqualTo("PRODUCT_010");
        assertDetail(read(MemberRole.OWNER), 1, 39_000, KRW);

        var after = readStoredPrices();
        assertThat(after.version()).isEqualTo(1);
        assertThat(after.legacySalePrice()).isEqualTo(before.legacySalePrice());
        assertThat(after.legacyAdditionalPrices()).isEqualTo(before.legacyAdditionalPrices());
        assertThat(after.book().baseCurrency()).isEqualTo(KRW);
        assertThat(after.book().productPrices()).containsExactlyInAnyOrder(productPrice(BASE_PRODUCT_PRICE, 39_000, KRW),
            productPrice(USD_PRODUCT_PRICE, 1_700, USD));
        assertThat(after.book().skuPrices()).containsExactlyInAnyOrder(skuPrice(BASE_ON_SALE_PRICE, ON_SALE_SKU, 0, KRW),
            skuPrice(BASE_STOPPED_PRICE, STOPPED_SKU, 200, KRW), skuPrice(BASE_ONLY_PRICE, BASE_ONLY_SKU, 0, KRW),
            skuPrice(USD_ON_SALE_PRICE, ON_SALE_SKU, 0, USD), skuPrice(USD_STOPPED_PRICE, STOPPED_SKU, 350, USD));
        assertThat(after.book().skuSalePrice(ON_SALE_SKU, USD)).contains(Money.of(1_700, USD));
        assertThat(after.book().skuSalePrice(STOPPED_SKU, USD)).contains(Money.of(2_050, USD));
        assertThat(after.book().skuSalePrice(BASE_ONLY_SKU, USD)).isEmpty();
    }

    @Test
    void duplicateSkuCurrencyRowRollsBackFlushedUsdUpdateAndParentVersion() {
        seed(KRW);
        var before = readStoredPrices();
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            products.bumpVersion(PRODUCT, before.version());
            var changedProduct = productPrice(USD_PRODUCT_PRICE, 1_700, USD);
            var changedSku = skuPrice(USD_STOPPED_PRICE, STOPPED_SKU, 350, USD);
            prices.updateAll(List.of(changedProduct), List.of(changedSku));
            assertThat(prices.findProductPrices(List.of(PRODUCT))).contains(changedProduct);
            assertThat(prices.findSkuPrices(List.of(STOPPED_SKU))).contains(changedSku);
            prices.insertAll(List.of(), List.of(skuPrice(USD_STOPPED_PRICE + 1, ON_SALE_SKU, 0, USD)));
        })).satisfies(this::assertSkuCurrencyConflict);

        assertThat(readStoredPrices()).isEqualTo(before);
    }

    void assertSkuCurrencyConflict(Throwable error) {
        // H2 이름에는 index 접미사가 붙으므로 실제 중복 제약의 SQLState를 확인한다.
        assertThat(error).isInstanceOfSatisfying(DataIntegrityViolationException.class, conflict ->
            assertThat(conflict.getMostSpecificCause()).isInstanceOfSatisfying(SQLException.class,
                sql -> assertThat(sql.getSQLState()).isEqualTo("23505")));
    }

    private void seed(CurrencyCode currency) {
        tx.executeWithoutResult(s -> {
            long baseAmount = currency == KRW ? 39_000 : 1_200;
            em.persist(CategoryEntity.builder().id(CATEGORY).name("합성 가격 분류").visible(true).build());
            em.persist(ProductEntity.builder().id(PRODUCT).categoryId(CATEGORY).name("합성 가격 상품").visible(true)
                .saleStatus(ON_SALE).salePriceAmount(baseAmount).salePriceCurrency(currency).build());
            em.persist(ProductOptionGroupEntity.builder().id(OPTION_GROUP).productId(PRODUCT).name("크기").displayOrder(0).build());
            for (int i = 0; i < SKU_IDS.size(); i++) {
                em.persist(ProductOptionValueEntity.builder().id(FIRST_OPTION + i).productId(PRODUCT).optionGroupId(OPTION_GROUP)
                    .name("크기 " + i).displayOrder(i).build());
            }
            em.persist(SkuEntity.builder().id(ON_SALE_SKU).productId(PRODUCT).optionValueKey(Long.toString(FIRST_OPTION)).saleStatus(ON_SALE)
                .additionalPriceAmount(0).additionalPriceCurrency(currency).build());
            em.persist(SkuEntity.builder().id(STOPPED_SKU).productId(PRODUCT).optionValueKey(Long.toString(FIRST_OPTION + 1)).saleStatus(STOP_SELLING)
                .additionalPriceAmount(200).additionalPriceCurrency(currency).build());
            em.persist(SkuEntity.builder().id(BASE_ONLY_SKU).productId(PRODUCT).optionValueKey(Long.toString(FIRST_OPTION + 2)).saleStatus(ON_SALE)
                .additionalPriceAmount(0).additionalPriceCurrency(currency).build());
            prices.insertAll(List.of(productPrice(BASE_PRODUCT_PRICE, baseAmount, currency)),
                List.of(skuPrice(BASE_ON_SALE_PRICE, ON_SALE_SKU, 0, currency), skuPrice(BASE_STOPPED_PRICE, STOPPED_SKU, 200, currency),
                    skuPrice(BASE_ONLY_PRICE, BASE_ONLY_SKU, 0, currency)));
            if (currency == KRW) {
                prices.insertAll(List.of(productPrice(USD_PRODUCT_PRICE, 1_200, USD)),
                    List.of(skuPrice(USD_ON_SALE_PRICE, ON_SALE_SKU, 0, USD), skuPrice(USD_STOPPED_PRICE, STOPPED_SKU, 200, USD)));
            }
        });
    }

    private StoredPrices readStoredPrices() {
        var readTx = new TransactionTemplate(transactions);
        readTx.setReadOnly(true);
        readTx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return readTx.execute(s -> {
            Product product = products.findAllByIdsIncludingHidden(List.of(PRODUCT)).getFirst();
            var ownedSkus = skus.findAllByProductId(PRODUCT);
            var skuStatuses = ownedSkus.stream().collect(Collectors.toMap(Sku::id, Sku::saleStatus));
            var legacyAdditionalPrices = ownedSkus.stream().collect(Collectors.toMap(Sku::id, Sku::additionalPrice));
            return new StoredPrices(product.version(), product.salePrice(), legacyAdditionalPrices,
                new PriceBook(PRODUCT, product.salePrice().currency(), skuStatuses, prices.findProductPrices(List.of(PRODUCT)), prices.findSkuPrices(SKU_IDS)));
        });
    }

    private MvcTestResult read(MemberRole role) {
        return mvc.get().uri(DETAIL).headers(headers -> authorize(headers, role)).exchange();
    }

    private MvcTestResult writePricing(MemberRole role, long version, long amount, CurrencyCode currency) {
        return write("/pricing", role, """
            {"version": %d, "salePrice": {"amount": %d, "currency": "%s"}}
            """.formatted(version, amount, currency));
    }

    private MvcTestResult writeSkus(MemberRole role, long version, long stoppedAmount, CurrencyCode currency) {
        return write("/skus", role, """
            {"version": %d, "skus": [
              {"skuId": "%d", "additionalPrice": {"amount": 0, "currency": "%s"}, "saleStatus": "ON_SALE"},
              {"skuId": "%d", "additionalPrice": {"amount": %d, "currency": "%s"}, "saleStatus": "STOP_SELLING"},
              {"skuId": "%d", "additionalPrice": {"amount": 0, "currency": "%s"}, "saleStatus": "ON_SALE"}
            ]}
            """.formatted(version, ON_SALE_SKU, currency, STOPPED_SKU, stoppedAmount, currency, BASE_ONLY_SKU, currency));
    }

    private MvcTestResult write(String suffix, MemberRole role, String body) {
        return mvc.put().uri(DETAIL + suffix).contentType(MediaType.APPLICATION_JSON).content(body)
            .headers(headers -> authorize(headers, role)).exchange();
    }

    private static void authorize(HttpHeaders headers, MemberRole role) {
        if (role != null) {
            headers.setBearerAuth(TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue());
        }
    }

    private static void assertDetail(MvcTestResult result, int version, int amount, CurrencyCode currency) {
        assertThat(result).hasStatusOk().bodyJson().extractingPath("$.dataBody.version").isEqualTo(version);
        assertThat(result).bodyJson().extractingPath("$.dataBody.salePrice.amount").isEqualTo(amount);
        assertThat(result).bodyJson().extractingPath("$.dataBody.salePrice.currency").isEqualTo(currency.name());
        assertThat(result).bodyJson().extractingPath("$.dataBody.skus[0].additionalPrice.currency").isEqualTo(currency.name());
        assertThat(result).bodyJson().extractingPath("$.dataBody.skus[1].additionalPrice.currency").isEqualTo(currency.name());
        assertThat(result).bodyJson().extractingPath("$.dataBody.skus[2].additionalPrice.currency").isEqualTo(currency.name());
    }

    private static ProductCurrencyPrice productPrice(long id, long amount, CurrencyCode currency) {
        return new ProductCurrencyPrice(id, PRODUCT, Money.of(amount, currency), null);
    }

    private static SkuCurrencyPrice skuPrice(long id, long skuId, long amount, CurrencyCode currency) {
        return new SkuCurrencyPrice(id, skuId, Money.of(amount, currency));
    }

    private record StoredPrices(long version, Money legacySalePrice, Map<Long, Money> legacyAdditionalPrices, PriceBook book) {}
}
