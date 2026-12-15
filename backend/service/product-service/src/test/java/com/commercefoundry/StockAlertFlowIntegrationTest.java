package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.SkuEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.StockAlertPolicyEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.StockEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.SkuRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.StockAlertPolicyRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.StockRepository;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 실제 빈 구성으로 정책 CRUD·목록·오류 봉투를 잇고 재고 수량을 바꾸지 않는지 확인한다. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class StockAlertFlowIntegrationTest {

    private static final long PRODUCT_ID = 229001L;
    private static final long SKU_ID = 229002L;
    private static final String POLICY = "/api/v1/admin/stocks/" + SKU_ID + "/low-stock-policy";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired private MockMvcTester mvc;
    @Autowired private ProductRepository products;
    @Autowired private SkuRepository skus;
    @Autowired private StockRepository stocks;
    @Autowired private StockAlertPolicyRepository policies;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        products.saveAndFlush(ProductEntity.builder().id(PRODUCT_ID).categoryId(1L).name("점검 상품").saleStatus(SaleStatus.ON_SALE)
            .visible(true).salePriceAmount(1000).salePriceCurrency(CurrencyCode.KRW).build());
        skus.saveAndFlush(SkuEntity.builder().id(SKU_ID).productId(PRODUCT_ID).optionValueKey("")
            .additionalPriceCurrency(CurrencyCode.KRW).saleStatus(SaleStatus.ON_SALE).build());
        stocks.saveAndFlush(StockEntity.builder().skuId(SKU_ID).stockManaged(true).availableQuantity(2).build());
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from product.reorder_suggestion");
        jdbc.update("delete from product.reorder_snapshot_state");
        for (long extra = SKU_ID + 1; extra <= SKU_ID + 5; extra++) {
            policies.deleteById(extra);
            stocks.deleteById(extra);
            skus.deleteById(extra);
        }
        policies.deleteById(SKU_ID);
        stocks.deleteById(SKU_ID);
        skus.deleteById(SKU_ID);
        products.deleteById(PRODUCT_ID);
    }

    @Test
    void policyRoundTripAndLowStockListLeaveStockUnchanged() {
        var initial = exchange("GET", POLICY, null, MemberRole.ADMIN);
        assertThat(initial).hasStatusOk();
        assertThat(body(initial).at("/dataBody/enabled").asBoolean()).isFalse();
        assertThat(body(initial).at("/dataBody/thresholdQuantity").isNull()).isTrue();
        var configured = exchange("PUT", POLICY, "{\"thresholdQuantity\":2}", MemberRole.ADMIN);
        assertThat(configured).hasStatusOk();
        assertThat(body(configured).at("/dataBody/skuId").asString()).isEqualTo(String.valueOf(SKU_ID));
        assertThat(body(configured).at("/dataBody/updatedAt").isNull()).isFalse();
        var low = exchange("GET", "/api/v1/admin/stocks/low?page=0&size=1", null, MemberRole.ADMIN);
        assertThat(low).hasStatusOk();
        assertThat(body(low).at("/dataBody/totalElements").asLong()).isOne();
        assertThat(body(low).at("/dataBody/contents/0/availableQuantity").asLong()).isEqualTo(2);

        assertThat(exchange("PUT", POLICY, "{\"thresholdQuantity\":1}", MemberRole.ADMIN)).hasStatusOk();
        assertThat(body(exchange("GET", "/api/v1/admin/stocks/low", null, MemberRole.ADMIN)).at("/dataBody/totalElements").asLong()).isZero();
        assertThat(exchange("DELETE", POLICY, null, MemberRole.ADMIN)).hasStatusOk();
        assertThat(exchange("DELETE", POLICY, null, MemberRole.ADMIN)).hasStatusOk();
        assertThat(body(exchange("GET", POLICY, null, MemberRole.ADMIN)).at("/dataBody/enabled").asBoolean()).isFalse();
        var stock = stocks.findById(SKU_ID).orElseThrow();
        assertThat(stock.getAvailableQuantity()).isEqualTo(2);
        assertThat(stock.isStockManaged()).isTrue();
    }

    @Test
    void velocityOptInRoundTripKeepsStoredValueWhenOmitted() {
        var initial = body(exchange("GET", POLICY, null, MemberRole.ADMIN));
        assertThat(initial.at("/dataBody/velocityThresholdEnabled").asBoolean()).isFalse();
        var created = body(exchange("PUT", POLICY, "{\"thresholdQuantity\":2}", MemberRole.ADMIN));
        assertThat(created.at("/dataBody/velocityThresholdEnabled").asBoolean()).as("신규는 꺼짐").isFalse();
        var optedIn = body(exchange("PUT", POLICY, "{\"thresholdQuantity\":2,\"velocityThresholdEnabled\":true}", MemberRole.ADMIN));
        assertThat(optedIn.at("/dataBody/velocityThresholdEnabled").asBoolean()).isTrue();
        var thresholdOnly = body(exchange("PUT", POLICY, "{\"thresholdQuantity\":3}", MemberRole.ADMIN));
        assertThat(thresholdOnly.at("/dataBody/thresholdQuantity").asLong()).isEqualTo(3);
        assertThat(thresholdOnly.at("/dataBody/velocityThresholdEnabled").asBoolean()).as("기준만 다시 저장해도 opt-in 유지").isTrue();
        var explicitNull = body(exchange("PUT", POLICY, "{\"thresholdQuantity\":3,\"velocityThresholdEnabled\":null}", MemberRole.ADMIN));
        assertThat(explicitNull.at("/dataBody/velocityThresholdEnabled").asBoolean()).isTrue();
        var optedOut = body(exchange("PUT", POLICY, "{\"thresholdQuantity\":3,\"velocityThresholdEnabled\":false}", MemberRole.ADMIN));
        assertThat(optedOut.at("/dataBody/velocityThresholdEnabled").asBoolean()).isFalse();
        assertThat(body(exchange("GET", POLICY, null, MemberRole.ADMIN)).at("/dataBody/velocityThresholdEnabled").asBoolean()).isFalse();
        assertThat(stocks.findById(SKU_ID).orElseThrow().getAvailableQuantity()).isEqualTo(2);
    }

    /**
     * H2 에서 판매 속도 기준 목록을 실제로 질의한다. A = SKU_ID(가용 2, 기준 1, opt-in, 재주문 시점 5), B(가용 3, 기준 1, opt-in 아님, 100),
     * C(가용 0, 기준 1, opt-in, 납기 없음 null), D(가용 4, 기준 4, opt-in, 2), E(가용 6, 기준 0, opt-in, 5 — 적용 기준 +1), F(가용 0, 기준 0, opt-in, 스냅숏 행 없음).
     */
    @Test
    void lowStockListAppliesVelocityOnlyWithFreshSnapshotAndOptIn() {
        long b = SKU_ID + 1;
        long c = SKU_ID + 2;
        long d = SKU_ID + 3;
        long e = SKU_ID + 4;
        long f = SKU_ID + 5;
        policy(SKU_ID, 1, true);
        sku(b, 3, 1, false);
        sku(c, 0, 1, true);
        sku(d, 4, 4, true);
        sku(e, 6, 0, true);
        sku(f, 0, 0, true);
        suggestion(SKU_ID, 5L);
        suggestion(b, 100L);
        suggestion(c, null);
        suggestion(d, 2L);
        suggestion(e, 5L);

        var none = lowStocks();
        assertThat(none.at("/totalElements").asLong()).as("스냅숏 상태 없음 → 고정 기준만").isEqualTo(3);
        assertThat(skuIds(none)).containsExactly(String.valueOf(c), String.valueOf(f), String.valueOf(d));

        snapshotCalculatedAt(Instant.now());
        var fresh = lowStocks();
        assertThat(fresh.at("/totalElements").asLong()).isEqualTo(4);
        assertThat(skuIds(fresh)).as("정렬은 가용 수량 → SKU 아이디 그대로")
            .containsExactly(String.valueOf(c), String.valueOf(f), String.valueOf(SKU_ID), String.valueOf(d));
        assertItem(fresh.at("/contents/0"), 1, 1, null, "FIXED");
        assertItem(fresh.at("/contents/1"), 0, 0, null, "FIXED");
        assertItem(fresh.at("/contents/2"), 5, 1, 5L, "SALES_VELOCITY");
        assertItem(fresh.at("/contents/3"), 4, 4, 2L, "FIXED");
        assertThat(fresh.at("/contents/2/thresholdBasis/name").asString()).isEqualTo("판매 속도 기준");
        var secondPage = body(exchange("GET", "/api/v1/admin/stocks/low?page=1&size=3", null, MemberRole.ADMIN)).at("/dataBody");
        assertThat(secondPage.at("/totalElements").asLong()).isEqualTo(4);
        assertThat(skuIds(secondPage)).containsExactly(String.valueOf(d));

        jdbc.update("update product.reorder_snapshot_state set calculated_at = ?", Timestamp.from(Instant.now().minus(Duration.ofHours(6)).minusSeconds(5)));
        var stale = lowStocks();
        assertThat(stale.at("/totalElements").asLong()).as("6시간 넘은 스냅숏 → 고정 기준만").isEqualTo(3);
        assertThat(skuIds(stale)).containsExactly(String.valueOf(c), String.valueOf(f), String.valueOf(d));
        assertItem(stale.at("/contents/2"), 4, 4, null, "FIXED");

        for (long skuId : new long[]{SKU_ID, b, c, d, e, f}) {
            assertThat(stocks.findById(skuId).map(StockEntity::getAvailableQuantity)).as("재고는 읽기만 한다").isPresent();
        }
        assertThat(stocks.findById(SKU_ID).orElseThrow().getAvailableQuantity()).isEqualTo(2);
    }

    @Test
    void invalidRequestsUseOwnFieldCodesAndMissingSkuIs404() {
        for (var invalid : Map.of("{}", "STOCK_ALERT_101", "{\"thresholdQuantity\":-1}", "STOCK_ALERT_102").entrySet()) {
            var result = exchange("PUT", POLICY, invalid.getKey(), MemberRole.ADMIN);
            assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
            assertThat(body(result).at("/dataHeader/resultCode").asString()).isEqualTo(invalid.getValue());
        }
        for (var invalid : Map.of("page=-1", "STOCK_ALERT_104", "size=0", "STOCK_ALERT_105", "size=101", "STOCK_ALERT_105").entrySet()) {
            var result = exchange("GET", "/api/v1/admin/stocks/low?" + invalid.getKey(), null, MemberRole.ADMIN);
            assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
            assertThat(body(result).at("/dataHeader/resultCode").asString()).isEqualTo(invalid.getValue());
        }
        var missing = exchange("PUT", "/api/v1/admin/stocks/999999/low-stock-policy", "{\"thresholdQuantity\":0}", MemberRole.ADMIN);
        assertThat(missing).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(body(missing).at("/dataHeader/resultCode").asString()).isEqualTo("STOCK_ALERT_001");
        var invalidSku = exchange("GET", "/api/v1/admin/stocks/0/low-stock-policy", null, MemberRole.ADMIN);
        assertThat(invalidSku).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(body(invalidSku).at("/dataHeader/resultCode").asString()).isEqualTo("STOCK_ALERT_103");
        assertThat(policies.existsById(SKU_ID)).isFalse();
    }

    @Test
    void anonymousAndCustomerCannotReadOrWritePolicies() {
        for (String method : new String[]{"GET", "PUT", "DELETE"}) {
            assertThat(exchange(method, POLICY, method.equals("PUT") ? "{\"thresholdQuantity\":0}" : null, null)).hasStatus(HttpStatus.UNAUTHORIZED);
            assertThat(exchange(method, POLICY, method.equals("PUT") ? "{\"thresholdQuantity\":0}" : null, MemberRole.CUSTOMER)).hasStatus(HttpStatus.FORBIDDEN);
        }
        assertThat(exchange("GET", "/api/v1/admin/stocks/low", null, null)).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(exchange("GET", "/api/v1/admin/stocks/low", null, MemberRole.CUSTOMER)).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(policies.existsById(SKU_ID)).isFalse();
    }

    private void sku(long skuId, long available, long threshold, boolean velocity) {
        skus.saveAndFlush(SkuEntity.builder().id(skuId).productId(PRODUCT_ID).optionValueKey(String.valueOf(skuId))
            .additionalPriceCurrency(CurrencyCode.KRW).saleStatus(SaleStatus.ON_SALE).build());
        stocks.saveAndFlush(StockEntity.builder().skuId(skuId).stockManaged(true).availableQuantity(available).build());
        policy(skuId, threshold, velocity);
    }

    private void policy(long skuId, long threshold, boolean velocity) {
        policies.saveAndFlush(StockAlertPolicyEntity.builder().skuId(skuId).thresholdQuantity(threshold).velocityThresholdEnabled(velocity).build());
    }

    private void suggestion(long skuId, Long reorderPoint) {
        boolean leadTime = reorderPoint != null;
        jdbc.update("""
            insert into product.reorder_suggestion (sku_id, created_at, updated_at, available_quantity, net_sold_quantity, effective_days, lead_time_days,
              lead_time_source, reorder_point_quantity, recommended_quantity, recent_sold_quantity, previous_sold_quantity, status, status_rank, uncertainties)
            values (?, current_timestamp, current_timestamp, 0, 10, 28, ?, ?, ?, ?, 0, 0, ?, ?, '')
            """, skuId, leadTime ? 14 : null, leadTime ? "SKU" : "NONE", reorderPoint, leadTime ? 0L : null,
            leadTime ? "SUFFICIENT" : "LEAD_TIME_MISSING", leadTime ? 2 : 1);
    }

    private void snapshotCalculatedAt(Instant calculatedAt) {
        jdbc.update("""
            insert into product.reorder_snapshot_state (name, created_at, updated_at, calculated_at, sales_window_days, safety_days, cover_days, sku_count)
            values ('DEFAULT', current_timestamp, current_timestamp, ?, 28, 7, 14, 5)
            """, Timestamp.from(calculatedAt));
    }

    private JsonNode lowStocks() {
        var result = exchange("GET", "/api/v1/admin/stocks/low?page=0&size=20", null, MemberRole.ADMIN);
        assertThat(result).hasStatusOk();
        return body(result).at("/dataBody");
    }

    private static List<String> skuIds(JsonNode page) {
        var ids = new ArrayList<String>();
        page.at("/contents").forEach(item -> ids.add(item.at("/skuId").asString()));
        return ids;
    }

    private static void assertItem(JsonNode item, long applied, long configured, Long velocity, String basis) {
        assertThat(item.at("/thresholdQuantity").asLong()).isEqualTo(applied);
        assertThat(item.at("/configuredThresholdQuantity").asLong()).isEqualTo(configured);
        if (velocity == null) {
            assertThat(item.at("/velocityThresholdQuantity").isNull()).isTrue();
        } else {
            assertThat(item.at("/velocityThresholdQuantity").asLong()).isEqualTo(velocity);
        }
        assertThat(item.at("/thresholdBasis/code").asString()).isEqualTo(basis);
    }

    private MvcTestResult exchange(String method, String uri, String content, MemberRole role) {
        var request = mvc.method(HttpMethod.valueOf(method)).uri(uri);
        if (role != null) {
            request = request.header(HttpHeaders.AUTHORIZATION,
                "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue());
        }
        if (content != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(content);
        }
        return request.exchange();
    }

    private static JsonNode body(MvcTestResult result) {
        return JSON.readTree(result.getResponse().getContentAsByteArray());
    }
}
