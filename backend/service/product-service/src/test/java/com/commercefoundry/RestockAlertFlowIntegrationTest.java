package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.SkuEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.StockEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.RestockAlertSubscriptionRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.SkuRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.StockRepository;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 실제 빈 구성으로 고객 재입고 알림 신청 · 멱등 · 거절 · 상한 · 취소 · 권한을 잇고 재고를 바꾸지 않는지 확인한다(#229 ③). */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class RestockAlertFlowIntegrationTest {

    private static final long PRODUCT_ID = 229301L;
    private static final long HIDDEN_PRODUCT_ID = 229302L;
    private static final long OTHER_PRODUCT_ID = 229303L;
    private static final long SOLD_OUT_SKU = 229311L;
    private static final long IN_STOCK_SKU = 229312L;
    private static final long STOPPED_SKU = 229313L;
    private static final long NO_STOCK_ROW_SKU = 229314L;
    private static final long OTHER_PRODUCT_SKU = 229315L;
    private static final long HIDDEN_PRODUCT_SKU = 229316L;
    private static final long DELETED_PRODUCT_ID = 229304L;
    private static final long DELETED_PRODUCT_SKU_BASE = 9_229_500L;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired private MockMvcTester mvc;
    @Autowired private ProductRepository products;
    @Autowired private SkuRepository skus;
    @Autowired private StockRepository stocks;
    @Autowired private RestockAlertSubscriptionRepository subscriptions;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        cleanUp();
        products.saveAllAndFlush(List.of(product(PRODUCT_ID, true), product(HIDDEN_PRODUCT_ID, false), product(OTHER_PRODUCT_ID, true)));
        skus.saveAllAndFlush(List.of(sku(SOLD_OUT_SKU, PRODUCT_ID, SaleStatus.ON_SALE), sku(IN_STOCK_SKU, PRODUCT_ID, SaleStatus.ON_SALE),
            sku(STOPPED_SKU, PRODUCT_ID, SaleStatus.STOP_SELLING), sku(NO_STOCK_ROW_SKU, PRODUCT_ID, SaleStatus.ON_SALE),
            sku(OTHER_PRODUCT_SKU, OTHER_PRODUCT_ID, SaleStatus.ON_SALE), sku(HIDDEN_PRODUCT_SKU, HIDDEN_PRODUCT_ID, SaleStatus.ON_SALE)));
        stocks.saveAllAndFlush(List.of(stock(SOLD_OUT_SKU, 0), stock(IN_STOCK_SKU, 3), stock(STOPPED_SKU, 0), stock(OTHER_PRODUCT_SKU, 0),
            stock(HIDDEN_PRODUCT_SKU, 0)));
    }

    @AfterEach
    void tearDown() {
        cleanUp();
    }

    @Test
    void soldOutSkuSubscriptionIsIdempotentListedAndCancellableWithoutTouchingStock() {
        var first = exchange("PUT", alert(PRODUCT_ID, SOLD_OUT_SKU), MemberRole.CUSTOMER);
        assertThat(first).hasStatusOk();
        assertThat(body(first).at("/dataBody/skuId").asString()).isEqualTo(String.valueOf(SOLD_OUT_SKU));
        assertThat(body(first).at("/dataBody/productId").asString()).isEqualTo(String.valueOf(PRODUCT_ID));
        String subscribedAt = body(first).at("/dataBody/subscribedAt").asString();
        assertThat(subscribedAt).isNotBlank();

        jdbc.update("update product.stock set available_quantity = 5 where sku_id = ?", SOLD_OUT_SKU);
        var again = exchange("PUT", alert(PRODUCT_ID, SOLD_OUT_SKU), MemberRole.CUSTOMER);
        assertThat(again).as("이미 신청했으면 재고가 바뀌어도 같은 신청이 돌아온다").hasStatusOk();
        assertThat(body(again).at("/dataBody/subscribedAt").asString()).isEqualTo(subscribedAt);
        assertThat(exchange("PUT", alert(PRODUCT_ID, NO_STOCK_ROW_SKU), MemberRole.CUSTOMER)).as("재고 행이 없으면 품절이다").hasStatusOk();

        var list = body(exchange("GET", "/api/v1/products/" + PRODUCT_ID + "/restock-alerts", MemberRole.CUSTOMER));
        assertThat(list.at("/dataBody/subscriptions").size()).isEqualTo(2);
        assertThat(list.at("/dataBody/subscriptions/0/skuId").asString()).isEqualTo(String.valueOf(SOLD_OUT_SKU));
        assertThat(list.at("/dataBody/subscriptions/0").has("memberId")).isFalse();

        assertThat(exchange("DELETE", alert(PRODUCT_ID, SOLD_OUT_SKU), MemberRole.CUSTOMER)).hasStatusOk();
        assertThat(exchange("DELETE", alert(PRODUCT_ID, SOLD_OUT_SKU), MemberRole.CUSTOMER)).hasStatusOk();
        assertThat(subscriptions.findByMemberIdAndSkuId(TestTokens.MEMBER_ID, SOLD_OUT_SKU)).isEmpty();
        assertThat(stocks.findById(SOLD_OUT_SKU).orElseThrow().getAvailableQuantity()).isEqualTo(5);
    }

    @Test
    void rejectsInStockStoppedOtherProductHiddenAndInvalidIds() {
        assertCode(exchange("PUT", alert(PRODUCT_ID, IN_STOCK_SKU), MemberRole.CUSTOMER), HttpStatus.CONFLICT, "RESTOCK_ALERT_004");
        assertCode(exchange("PUT", alert(PRODUCT_ID, STOPPED_SKU), MemberRole.CUSTOMER), HttpStatus.CONFLICT, "RESTOCK_ALERT_003");
        assertCode(exchange("PUT", alert(PRODUCT_ID, OTHER_PRODUCT_SKU), MemberRole.CUSTOMER), HttpStatus.NOT_FOUND, "RESTOCK_ALERT_002");
        assertCode(exchange("PUT", alert(HIDDEN_PRODUCT_ID, HIDDEN_PRODUCT_SKU), MemberRole.CUSTOMER), HttpStatus.NOT_FOUND, "RESTOCK_ALERT_001");
        assertCode(exchange("PUT", alert(0, SOLD_OUT_SKU), MemberRole.CUSTOMER), HttpStatus.BAD_REQUEST, "RESTOCK_ALERT_101");
        assertCode(exchange("PUT", alert(PRODUCT_ID, 0), MemberRole.CUSTOMER), HttpStatus.BAD_REQUEST, "RESTOCK_ALERT_102");
        assertThat(subscriptions.count()).isZero();
    }

    @Test
    void memberLimitIsEnforcedButExistingSubscriptionStillReturns() {
        for (int index = 0; index < 100; index++) {
            jdbc.update("insert into product.restock_alert_subscription (id, created_at, updated_at, member_id, sku_id) values (?, ?, ?, ?, ?)",
                9_229_000L + index, Timestamp.from(Instant.now()), Timestamp.from(Instant.now()), TestTokens.MEMBER_ID, 9_229_000L + index);
        }
        assertCode(exchange("PUT", alert(PRODUCT_ID, SOLD_OUT_SKU), MemberRole.CUSTOMER), HttpStatus.CONFLICT, "RESTOCK_ALERT_005");
        assertThat(subscriptions.findByMemberIdAndSkuId(TestTokens.MEMBER_ID, SOLD_OUT_SKU)).isEmpty();
    }

    @Test
    void subscriptionsOnDeletedProductsDoNotCountTowardMemberLimit() {
        products.saveAndFlush(product(DELETED_PRODUCT_ID, true));
        List<SkuEntity> deletedProductSkus = new ArrayList<>();
        for (int index = 0; index < 100; index++) {
            deletedProductSkus.add(sku(DELETED_PRODUCT_SKU_BASE + index, DELETED_PRODUCT_ID, SaleStatus.ON_SALE));
        }
        skus.saveAllAndFlush(deletedProductSkus);
        for (SkuEntity sku : deletedProductSkus) {
            jdbc.update("insert into product.restock_alert_subscription (id, created_at, updated_at, member_id, sku_id) values (?, ?, ?, ?, ?)",
                sku.getId(), Timestamp.from(Instant.now()), Timestamp.from(Instant.now()), TestTokens.MEMBER_ID, sku.getId());
        }
        assertCode(exchange("PUT", alert(PRODUCT_ID, SOLD_OUT_SKU), MemberRole.CUSTOMER), HttpStatus.CONFLICT, "RESTOCK_ALERT_005");

        jdbc.update("update product.product set deleted_at = ?, visible = false, sale_status = 'STOP_SELLING' where id = ?",
            Timestamp.from(Instant.now()), DELETED_PRODUCT_ID);
        assertThat(exchange("PUT", alert(PRODUCT_ID, SOLD_OUT_SKU), MemberRole.CUSTOMER))
            .as("삭제된 상품의 신청은 다시 발송될 수 없어 상한에 들지 않는다").hasStatusOk();
        assertThat(subscriptions.count()).as("삭제된 상품의 신청 행은 지우지 않는다").isEqualTo(101);

        assertThat(exchange("DELETE", alert(DELETED_PRODUCT_ID, DELETED_PRODUCT_SKU_BASE), MemberRole.CUSTOMER))
            .as("삭제된 상품의 신청도 본인이 취소할 수 있다").hasStatusOk();
        assertThat(subscriptions.findByMemberIdAndSkuId(TestTokens.MEMBER_ID, DELETED_PRODUCT_SKU_BASE)).isEmpty();
    }

    @Test
    void concurrentSameSubscriptionsLeaveOneRowAndBothSucceed() throws Exception {
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> { start.await(10, TimeUnit.SECONDS); return exchange("PUT", alert(PRODUCT_ID, SOLD_OUT_SKU), MemberRole.CUSTOMER); });
            var two = pool.submit(() -> { start.await(10, TimeUnit.SECONDS); return exchange("PUT", alert(PRODUCT_ID, SOLD_OUT_SKU), MemberRole.CUSTOMER); });
            start.countDown();
            assertThat(one.get(20, TimeUnit.SECONDS)).hasStatusOk();
            assertThat(two.get(20, TimeUnit.SECONDS)).hasStatusOk();
        }
        assertThat(subscriptions.findAll().stream().filter(row -> row.getSkuId() == SOLD_OUT_SKU)).hasSize(1);
    }

    @Test
    void onlyLoggedInCustomersCanUseIt() {
        for (String method : new String[]{"PUT", "DELETE"}) {
            assertThat(exchange(method, alert(PRODUCT_ID, SOLD_OUT_SKU), null)).hasStatus(HttpStatus.UNAUTHORIZED);
            assertThat(exchange(method, alert(PRODUCT_ID, SOLD_OUT_SKU), MemberRole.ADMIN)).hasStatus(HttpStatus.FORBIDDEN);
        }
        assertThat(exchange("GET", "/api/v1/products/" + PRODUCT_ID + "/restock-alerts", null)).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(subscriptions.count()).isZero();
    }

    private void cleanUp() {
        jdbc.update("delete from product.restock_alert_subscription");
        for (long skuId : List.of(SOLD_OUT_SKU, IN_STOCK_SKU, STOPPED_SKU, NO_STOCK_ROW_SKU, OTHER_PRODUCT_SKU, HIDDEN_PRODUCT_SKU)) {
            stocks.deleteById(skuId);
            skus.deleteById(skuId);
        }
        jdbc.update("delete from product.sku where product_id = ?", DELETED_PRODUCT_ID);
        for (long productId : List.of(PRODUCT_ID, HIDDEN_PRODUCT_ID, OTHER_PRODUCT_ID, DELETED_PRODUCT_ID)) {
            products.deleteById(productId);
        }
    }

    private static String alert(long productId, long skuId) {
        return "/api/v1/products/" + productId + "/restock-alerts/" + skuId;
    }

    private static void assertCode(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(body(result).at("/dataHeader/resultCode").asString()).isEqualTo(code);
    }

    private MvcTestResult exchange(String method, String uri, MemberRole role) {
        var request = mvc.method(HttpMethod.valueOf(method)).uri(uri);
        if (role != null) {
            request = request.header(HttpHeaders.AUTHORIZATION,
                "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue());
        }
        return request.exchange();
    }

    private static JsonNode body(MvcTestResult result) {
        return JSON.readTree(result.getResponse().getContentAsByteArray());
    }

    private static ProductEntity product(long id, boolean visible) {
        return ProductEntity.builder().id(id).categoryId(1L).name("재입고 상품" + id).saleStatus(SaleStatus.ON_SALE).visible(visible)
            .salePriceAmount(1000).salePriceCurrency(CurrencyCode.KRW).build();
    }

    private static SkuEntity sku(long id, long productId, SaleStatus status) {
        return SkuEntity.builder().id(id).productId(productId).optionValueKey(String.valueOf(id)).additionalPriceCurrency(CurrencyCode.KRW)
            .saleStatus(status).build();
    }

    private static StockEntity stock(long skuId, long available) {
        return StockEntity.builder().skuId(skuId).stockManaged(true).availableQuantity(available).build();
    }
}
