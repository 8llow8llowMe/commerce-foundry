package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.SkuEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.StockEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.SkuRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.StockRepository;
import com.commercefoundry.domainlayer.product.application.port.in.StockReorderSnapshotUseCase;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.sql.Timestamp;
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

/**
 * 실제 빈 구성으로 "재주문 설정 → 결제 확정 판매 → 재계산 → 어드민 추천 목록"을 잇는다(#229 ②). 재계산은 게이트와 무관하게 유스케이스를 직접 부르고,
 * 게이트 · 스케줄 등록은 {@code StockReorderSnapshotActivationTest} 가 본다. 목록은 원가 · 공급처를 싣지 않고 상태 · 불확실성을 업무 문구로 낸다.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class StockReorderSuggestionFlowIntegrationTest {

    private static final long PRODUCT_ID = 229201L;
    private static final long SKU_ID = 229202L;
    private static final long RESERVATION_ID = 229203L;
    private static final String LIST = "/api/v1/admin/stocks/reorder-suggestions";
    private static final String EXPLANATION_INPUT = "/internal/v1/stocks/reorder-suggestions/{skuId}/explanation-input";
    private static final StockReorderPolicy.Settings SETTINGS = new StockReorderPolicy.Settings(28, null, 7, 14, 5);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired private MockMvcTester mvc;
    @Autowired private ProductRepository products;
    @Autowired private SkuRepository skus;
    @Autowired private StockRepository stocks;
    @Autowired private StockReorderSnapshotUseCase snapshotUseCase;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        cleanUp();
        products.saveAndFlush(ProductEntity.builder().id(PRODUCT_ID).categoryId(1L).name("재주문 추천 상품").saleStatus(SaleStatus.ON_SALE)
            .visible(true).salePriceAmount(1000).salePriceCurrency(CurrencyCode.KRW).build());
        skus.saveAndFlush(SkuEntity.builder().id(SKU_ID).productId(PRODUCT_ID).optionValueKey("")
            .additionalPriceCurrency(CurrencyCode.KRW).saleStatus(SaleStatus.ON_SALE).build());
        stocks.saveAndFlush(StockEntity.builder().skuId(SKU_ID).stockManaged(true).availableQuantity(5).build());
        Timestamp oneHourAgo = Timestamp.from(Instant.now().minusSeconds(3600));
        jdbc.update("insert into product.stock_reservation (id, created_at, updated_at, active_order_id, confirmed_at, expires_at, order_id, status, version)"
            + " values (?, ?, ?, ?, ?, ?, ?, 'CONFIRMED', 0)", RESERVATION_ID, oneHourAgo, oneHourAgo, RESERVATION_ID, oneHourAgo, oneHourAgo, RESERVATION_ID);
        jdbc.update("insert into product.stock_reservation_item (id, created_at, updated_at, deducted, quantity, reservation_id, sku_id)"
            + " values (?, ?, ?, true, 10, ?, ?)", RESERVATION_ID, oneHourAgo, oneHourAgo, RESERVATION_ID, SKU_ID);
    }

    @AfterEach
    void tearDown() {
        cleanUp();
    }

    @Test
    void beforeFirstCalculationListIsEmptyAndStale() {
        var result = exchange(LIST, MemberRole.ADMIN);
        assertThat(result).hasStatusOk();
        assertThat(body(result).at("/dataBody/calculatedAt").isNull()).isTrue();
        assertThat(body(result).at("/dataBody/stale").asBoolean()).isTrue();
        assertThat(body(result).at("/dataBody/suggestions/totalElements").asLong()).isZero();
    }

    @Test
    void settingAndSaleProduceReorderNowAfterRecalculationAndFilterWorks() {
        jdbc.update("insert into product.product_option_group (id, created_at, updated_at, product_id, name, display_order)"
            + " values (229204, current_timestamp, current_timestamp, ?, ?, 0)", PRODUCT_ID, "색상");
        jdbc.update("insert into product.product_option_value (id, created_at, updated_at, product_id, option_group_id, name, display_order)"
            + " values (229205, current_timestamp, current_timestamp, ?, 229204, ?, 0)", PRODUCT_ID, "빨강");
        jdbc.update("update product.sku set option_value_key = '229205' where id = ?", SKU_ID);
        assertThat(mvc.put().uri("/api/v1/admin/stocks/" + SKU_ID + "/reorder-setting").header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.ADMIN))
            .contentType(MediaType.APPLICATION_JSON).content("{\"leadTimeDays\":14}").exchange()).hasStatusOk();

        assertThat(snapshotUseCase.recalculate(SETTINGS).replaced()).isTrue();

        JsonNode list = body(exchange(LIST + "?status=REORDER_NOW&size=100", MemberRole.MANAGER));
        assertThat(list.at("/dataBody/calculatedAt").isNull()).isFalse();
        assertThat(list.at("/dataBody/stale").asBoolean()).isFalse();
        assertThat(list.at("/dataBody/salesWindowDays").asInt()).isEqualTo(28);
        JsonNode item = findSku(list);
        assertThat(item).as("같은 컨텍스트의 다른 시험 데이터와 섞여도 이 SKU 행이 있어야 한다").isNotNull();
        for (JsonNode row : list.at("/dataBody/suggestions/contents")) {
            assertThat(row.at("/status/code").asString()).isEqualTo("REORDER_NOW");
        }
        assertThat(item.at("/productName").asString()).isEqualTo("재주문 추천 상품");
        assertThat(item.at("/optionValueKey").asString()).isEqualTo("229205");
        assertThat(item.at("/optionName").asString()).isEqualTo("색상: 빨강");
        assertThat(item.at("/netSoldQuantity").asLong()).isEqualTo(10);
        assertThat(item.at("/availableQuantity").asLong()).isEqualTo(5);
        // 등록 당일 SKU: D = 1일, 하루 10개 → 재주문점 10 × 21 = 210, 목표 10 × 35 = 350, 추천 350 − 5 = 345
        assertThat(item.at("/reorderPointQuantity").asLong()).isEqualTo(210);
        assertThat(item.at("/recommendedQuantity").asLong()).isEqualTo(345);
        assertThat(item.at("/status/code").asString()).isEqualTo("REORDER_NOW");
        assertThat(item.at("/status/name").asString()).isEqualTo("지금 주문 필요");
        assertThat(item.at("/leadTimeSource/name").asString()).isEqualTo("상품별 납기");
        List<String> uncertaintyNames = new ArrayList<>();
        for (JsonNode uncertainty : item.at("/uncertainties")) {
            uncertaintyNames.add(uncertainty.at("/name").asString());
        }
        assertThat(uncertaintyNames).containsExactly("입고 예정 모름", "판매 기간 짧음");
        assertThat(item.has("cost")).isFalse();
        assertThat(item.has("supplier")).isFalse();

        assertThat(findSku(body(exchange(LIST + "?status=SUFFICIENT&size=100", MemberRole.ADMIN)))).as("다른 상태로 거르면 빠진다").isNull();
        assertThat(stocks.findById(SKU_ID).orElseThrow().getAvailableQuantity()).as("재고는 그대로").isEqualTo(5);
    }

    @Test
    void invalidParametersAndUnauthorizedCallersAreRejected() {
        for (var invalid : Map.of("page=-1", "STOCK_REORDER_104", "size=0", "STOCK_REORDER_105", "size=101", "STOCK_REORDER_105").entrySet()) {
            var result = exchange(LIST + "?" + invalid.getKey(), MemberRole.ADMIN);
            assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
            assertThat(body(result).at("/dataHeader/resultCode").asString()).isEqualTo(invalid.getValue());
        }
        assertThat(exchange(LIST + "?status=UNKNOWN", MemberRole.ADMIN)).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(exchange(LIST, null)).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(exchange(LIST, MemberRole.CUSTOMER)).hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void explanationInputReadsOnlyPersistedFactsAndCurrentProductName() {
        assertThat(mvc.put().uri("/api/v1/admin/stocks/" + SKU_ID + "/reorder-setting").header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.ADMIN))
            .contentType(MediaType.APPLICATION_JSON).content("{\"leadTimeDays\":14}").exchange()).hasStatusOk();
        assertThat(snapshotUseCase.recalculate(SETTINGS).replaced()).isTrue();
        JsonNode list = body(exchange(LIST + "?status=REORDER_NOW&size=100", MemberRole.ADMIN));
        JsonNode recommendation = findSku(list);
        assertThat(recommendation).isNotNull();
        assertThat(recommendation.at("/optionName").isNull()).isTrue();
        String calculatedAt = list.at("/dataBody/calculatedAt").asString();
        var suggestionBefore = jdbc.queryForMap("select * from product.reorder_suggestion where sku_id = ?", SKU_ID);
        var stateBefore = jdbc.queryForMap("select * from product.reorder_snapshot_state");

        jdbc.update("update product.product set name = ? where id = ?", "이름을 바꾼 재주문 추천 상품", PRODUCT_ID);
        var result = explanationInput(SKU_ID, calculatedAt, operations());

        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        JsonNode payload = body(result).at("/dataBody");
        assertThat(payload.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder(
            "skuId", "calculatedAt", "productName", "salesWindowDays", "safetyDays", "coverDays", "availableQuantity",
            "netSoldQuantity", "effectiveDays", "recentSoldQuantity", "previousSoldQuantity", "daysOfCover", "leadTimeDays",
            "leadTimeSource", "incomingQuantity", "reorderPointQuantity", "recommendedQuantity", "status", "uncertainties"
        );
        assertThat(payload.at("/skuId").isString()).isTrue();
        assertThat(payload.at("/skuId").asString()).isEqualTo(Long.toString(SKU_ID));
        assertThat(payload.at("/calculatedAt").asString()).isEqualTo(calculatedAt);
        assertThat(payload.at("/productName").asString()).isEqualTo("이름을 바꾼 재주문 추천 상품");
        assertThat(payload.at("/salesWindowDays").asInt()).isEqualTo(28);
        assertThat(payload.at("/safetyDays").asInt()).isEqualTo(7);
        assertThat(payload.at("/coverDays").asInt()).isEqualTo(14);
        for (String field : List.of("availableQuantity", "netSoldQuantity", "effectiveDays", "recentSoldQuantity", "previousSoldQuantity",
            "daysOfCover", "leadTimeDays", "incomingQuantity", "reorderPointQuantity", "recommendedQuantity")) {
            assertThat(payload.get(field)).as(field).isEqualTo(recommendation.get(field));
        }
        assertThat(payload.at("/leadTimeSource").asString()).isEqualTo("SKU");
        assertThat(payload.at("/status").asString()).isEqualTo("REORDER_NOW");
        assertThat(payload.at("/uncertainties/0").asString()).isEqualTo("INCOMING_UNKNOWN");
        assertThat(payload.at("/uncertainties/1").asString()).isEqualTo("SHORT_HISTORY");

        assertThat(jdbc.queryForMap("select * from product.reorder_suggestion where sku_id = ?", SKU_ID)).isEqualTo(suggestionBefore);
        assertThat(jdbc.queryForMap("select * from product.reorder_snapshot_state")).isEqualTo(stateBefore);
        assertThat(stocks.findById(SKU_ID).orElseThrow().getAvailableQuantity()).isEqualTo(5);
    }

    @Test
    void explanationInputChecksExactSnapshotBeforeLookingForSku() {
        String initial = "2000-01-01T00:00:00.123456Z";
        String authorization = operations();
        assertFailure(explanationInput(SKU_ID, initial, authorization), HttpStatus.NOT_FOUND, "STOCK_REORDER_004");

        assertThat(snapshotUseCase.recalculate(SETTINGS).replaced()).isTrue();
        // 저장된 시각이 오래되어도 여전히 현재 세대면 조회한다. 마이크로초 미만 차이는 다른 시각으로 본다.
        jdbc.update("update product.reorder_snapshot_state set calculated_at = ?", Timestamp.from(Instant.parse(initial)));
        assertFailure(explanationInput(Long.MAX_VALUE, "2000-01-01T00:00:00.123456001Z", authorization), HttpStatus.CONFLICT, "STOCK_REORDER_005");
        assertFailure(explanationInput(Long.MAX_VALUE, initial, authorization), HttpStatus.NOT_FOUND, "STOCK_REORDER_004");

        var oldButCurrent = explanationInput(SKU_ID, initial, authorization);
        assertThat(oldButCurrent).hasStatusOk();
        assertThat(body(oldButCurrent).at("/dataBody/leadTimeDays").isNull()).isTrue();
        assertThat(body(oldButCurrent).at("/dataBody/recommendedQuantity").isNull()).isTrue();

        assertThat(snapshotUseCase.recalculate(SETTINGS).replaced()).isTrue();
        assertFailure(explanationInput(SKU_ID, initial, authorization), HttpStatus.CONFLICT, "STOCK_REORDER_005");
        String refreshed = body(exchange(LIST, MemberRole.ADMIN)).at("/dataBody/calculatedAt").asString();
        jdbc.update("update product.product set deleted_at = ?, visible = false, sale_status = 'STOP_SELLING' where id = ?",
            Timestamp.from(Instant.now()), PRODUCT_ID);
        assertFailure(explanationInput(SKU_ID, refreshed, authorization), HttpStatus.NOT_FOUND, "STOCK_REORDER_004");
    }

    @Test
    void explanationInputRequiresOperationsServiceAndValidParameters() {
        String calculatedAt = "2000-01-01T00:00:00Z";
        assertFailure(explanationInput(SKU_ID, calculatedAt, null), HttpStatus.UNAUTHORIZED, "SECURITY_007");
        assertFailure(explanationInput(SKU_ID, calculatedAt, bearer(MemberRole.ADMIN)), HttpStatus.UNAUTHORIZED, "SECURITY_007");
        assertFailure(explanationInput(SKU_ID, calculatedAt, TestServiceTokens.bearer("order-service", "product-service")),
            HttpStatus.FORBIDDEN, "SECURITY_005");
        assertFailure(explanationInput(0L, calculatedAt, operations()), HttpStatus.BAD_REQUEST, "STOCK_REORDER_101");
        assertFailure(explanationInput(SKU_ID, null, operations()), HttpStatus.BAD_REQUEST, "PRODUCT_199");
        assertFailure(explanationInput(SKU_ID, "bad", operations()), HttpStatus.BAD_REQUEST, "PRODUCT_198");
    }

    private MvcTestResult explanationInput(long skuId, String calculatedAt, String authorization) {
        var request = mvc.get().uri(EXPLANATION_INPUT, skuId);
        if (calculatedAt != null) {
            request = request.param("calculatedAt", calculatedAt);
        }
        if (authorization != null) {
            request = request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        return request.exchange();
    }

    private static String operations() {
        return TestServiceTokens.bearer("operations-service", "product-service");
    }

    private static void assertFailure(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(body(result).at("/dataHeader/resultCode").asString()).isEqualTo(code);
        assertThat(body(result).at("/dataBody").isNull()).isTrue();
    }

    private void cleanUp() {
        jdbc.update("delete from product.reorder_suggestion");
        jdbc.update("delete from product.reorder_snapshot_state");
        jdbc.update("delete from product.stock_reservation_item where reservation_id = ?", RESERVATION_ID);
        jdbc.update("delete from product.stock_reservation where id = ?", RESERVATION_ID);
        jdbc.update("delete from product.sku_reorder_setting where sku_id = ?", SKU_ID);
        stocks.deleteById(SKU_ID);
        skus.deleteById(SKU_ID);
        jdbc.update("delete from product.product_option_value where product_id = ?", PRODUCT_ID);
        jdbc.update("delete from product.product_option_group where product_id = ?", PRODUCT_ID);
        products.deleteById(PRODUCT_ID);
    }

    private static JsonNode findSku(JsonNode list) {
        for (JsonNode row : list.at("/dataBody/suggestions/contents")) {
            if (row.at("/skuId").asString().equals(String.valueOf(SKU_ID))) {
                return row;
            }
        }
        return null;
    }

    private MvcTestResult exchange(String uri, MemberRole role) {
        var request = mvc.method(HttpMethod.GET).uri(uri);
        if (role != null) {
            request = request.header(HttpHeaders.AUTHORIZATION, bearer(role));
        }
        return request.exchange();
    }

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }

    private static JsonNode body(MvcTestResult result) {
        return JSON.readTree(result.getResponse().getContentAsByteArray());
    }
}
