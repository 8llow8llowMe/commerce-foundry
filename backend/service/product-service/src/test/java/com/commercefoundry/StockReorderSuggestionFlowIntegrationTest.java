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

    private void cleanUp() {
        jdbc.update("delete from product.reorder_suggestion");
        jdbc.update("delete from product.reorder_snapshot_state");
        jdbc.update("delete from product.stock_reservation_item where reservation_id = ?", RESERVATION_ID);
        jdbc.update("delete from product.stock_reservation where id = ?", RESERVATION_ID);
        jdbc.update("delete from product.sku_reorder_setting where sku_id = ?", SKU_ID);
        stocks.deleteById(SKU_ID);
        skus.deleteById(SKU_ID);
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
