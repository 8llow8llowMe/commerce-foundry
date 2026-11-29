package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.SkuEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.StockEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.SkuReorderSettingRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.SkuRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.StockRepository;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 실제 빈 구성으로 재주문 설정 CRUD · 오류 봉투 · 권한을 잇고 재고 수량을 바꾸지 않는지 확인한다. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class StockReorderSettingFlowIntegrationTest {

    private static final long PRODUCT_ID = 229101L;
    private static final long SKU_ID = 229102L;
    private static final String SETTING = "/api/v1/admin/stocks/" + SKU_ID + "/reorder-setting";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired private MockMvcTester mvc;
    @Autowired private ProductRepository products;
    @Autowired private SkuRepository skus;
    @Autowired private StockRepository stocks;
    @Autowired private SkuReorderSettingRepository settings;

    @BeforeEach
    void setUp() {
        products.saveAndFlush(ProductEntity.builder().id(PRODUCT_ID).categoryId(1L).name("재주문 점검 상품").saleStatus(SaleStatus.ON_SALE)
            .visible(true).salePriceAmount(1000).salePriceCurrency(CurrencyCode.KRW).build());
        skus.saveAndFlush(SkuEntity.builder().id(SKU_ID).productId(PRODUCT_ID).optionValueKey("")
            .additionalPriceCurrency(CurrencyCode.KRW).saleStatus(SaleStatus.ON_SALE).build());
        stocks.saveAndFlush(StockEntity.builder().skuId(SKU_ID).stockManaged(true).availableQuantity(7).build());
    }

    @AfterEach
    void tearDown() {
        settings.deleteById(SKU_ID);
        stocks.deleteById(SKU_ID);
        skus.deleteById(SKU_ID);
        products.deleteById(PRODUCT_ID);
    }

    @Test
    void settingRoundTripKeepsIncomingStampWhenOnlyLeadTimeChangesAndLeavesStockUnchanged() {
        var initial = exchange("GET", SETTING, null, MemberRole.ADMIN);
        assertThat(initial).hasStatusOk();
        assertThat(body(initial).at("/dataBody/configured").asBoolean()).isFalse();
        assertThat(body(initial).at("/dataBody/leadTimeDays").isNull()).isTrue();

        var configured = exchange("PUT", SETTING, "{\"leadTimeDays\":14,\"incomingQuantity\":30}", MemberRole.ADMIN);
        assertThat(configured).hasStatusOk();
        assertThat(body(configured).at("/dataBody/skuId").asString()).isEqualTo(String.valueOf(SKU_ID));
        assertThat(body(configured).at("/dataBody/configured").asBoolean()).isTrue();
        assertThat(body(configured).at("/dataBody/leadTimeDays").asInt()).isEqualTo(14);
        assertThat(body(configured).at("/dataBody/incomingQuantity").asLong()).isEqualTo(30);
        String incomingStamp = body(configured).at("/dataBody/incomingUpdatedAt").asString();
        assertThat(incomingStamp).isNotBlank();

        var leadTimeChanged = exchange("PUT", SETTING, "{\"leadTimeDays\":21,\"incomingQuantity\":30}", MemberRole.ADMIN);
        assertThat(leadTimeChanged).hasStatusOk();
        assertThat(body(leadTimeChanged).at("/dataBody/leadTimeDays").asInt()).isEqualTo(21);
        assertThat(body(leadTimeChanged).at("/dataBody/incomingUpdatedAt").asString()).isEqualTo(incomingStamp);

        var incomingUnknown = exchange("PUT", SETTING, "{\"leadTimeDays\":21}", MemberRole.ADMIN);
        assertThat(incomingUnknown).hasStatusOk();
        assertThat(body(incomingUnknown).at("/dataBody/incomingQuantity").isNull()).isTrue();
        assertThat(body(incomingUnknown).at("/dataBody/incomingUpdatedAt").isNull()).isTrue();

        assertThat(exchange("DELETE", SETTING, null, MemberRole.ADMIN)).hasStatusOk();
        assertThat(exchange("DELETE", SETTING, null, MemberRole.ADMIN)).hasStatusOk();
        assertThat(body(exchange("GET", SETTING, null, MemberRole.ADMIN)).at("/dataBody/configured").asBoolean()).isFalse();
        var stock = stocks.findById(SKU_ID).orElseThrow();
        assertThat(stock.getAvailableQuantity()).isEqualTo(7);
        assertThat(stock.isStockManaged()).isTrue();
    }

    @Test
    void invalidRequestsUseOwnCodesAndMissingSkuIs404() {
        var invalids = Map.of(
            "{\"leadTimeDays\":0}", "STOCK_REORDER_102",
            "{\"leadTimeDays\":366}", "STOCK_REORDER_102",
            "{\"incomingQuantity\":-1}", "STOCK_REORDER_103",
            "{}", "STOCK_REORDER_003",
            "{\"leadTimeDays\":null,\"incomingQuantity\":null}", "STOCK_REORDER_003");
        for (var invalid : invalids.entrySet()) {
            var result = exchange("PUT", SETTING, invalid.getKey(), MemberRole.ADMIN);
            assertThat(result.getResponse().getStatus()).as(invalid.getKey()).isEqualTo(HttpStatus.BAD_REQUEST.value());
            assertThat(body(result).at("/dataHeader/resultCode").asString()).as(invalid.getKey()).isEqualTo(invalid.getValue());
        }
        var missing = exchange("PUT", "/api/v1/admin/stocks/999999/reorder-setting", "{\"leadTimeDays\":7}", MemberRole.ADMIN);
        assertThat(missing).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(body(missing).at("/dataHeader/resultCode").asString()).isEqualTo("STOCK_REORDER_001");
        var invalidSku = exchange("GET", "/api/v1/admin/stocks/0/reorder-setting", null, MemberRole.ADMIN);
        assertThat(invalidSku).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(body(invalidSku).at("/dataHeader/resultCode").asString()).isEqualTo("STOCK_REORDER_101");
        assertThat(settings.existsById(SKU_ID)).isFalse();
    }

    @Test
    void anonymousAndCustomerCannotReadOrWriteSettings() {
        for (String method : new String[]{"GET", "PUT", "DELETE"}) {
            String content = method.equals("PUT") ? "{\"leadTimeDays\":7}" : null;
            assertThat(exchange(method, SETTING, content, null)).hasStatus(HttpStatus.UNAUTHORIZED);
            assertThat(exchange(method, SETTING, content, MemberRole.CUSTOMER)).hasStatus(HttpStatus.FORBIDDEN);
        }
        assertThat(settings.existsById(SKU_ID)).isFalse();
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
