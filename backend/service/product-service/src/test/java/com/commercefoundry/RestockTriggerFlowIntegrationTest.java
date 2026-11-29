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
import com.commercefoundry.global.messaging.OutboxEntity;
import com.commercefoundry.global.messaging.OutboxRepository;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 실제 빈 구성으로 "고객 재입고 신청 → 어드민 재고 조정 → 재입고 마케팅 트리거 outbox · 신청 삭제"를 잇는다(#229 ③-2b). 메시징은 꺼져 있다 —
 * outbox 행은 쌓이기만 한다. 페이로드는 #230 트리거 계약(시나리오 · 회원 · 대상 키 · 시각, 개인정보 없음)을 따른다.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class RestockTriggerFlowIntegrationTest {

    private static final long PRODUCT_ID = 229401L;
    private static final long SKU_ID = 229411L;
    private static final long STOPPED_PRODUCT_ID = 229402L;
    private static final long STOPPED_SKU_ID = 229412L;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired private MockMvcTester mvc;
    @Autowired private ProductRepository products;
    @Autowired private SkuRepository skus;
    @Autowired private StockRepository stocks;
    @Autowired private RestockAlertSubscriptionRepository subscriptions;
    @Autowired private OutboxRepository outbox;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        cleanUp();
        products.saveAllAndFlush(List.of(product(PRODUCT_ID), product(STOPPED_PRODUCT_ID)));
        skus.saveAllAndFlush(List.of(sku(SKU_ID, PRODUCT_ID), sku(STOPPED_SKU_ID, STOPPED_PRODUCT_ID)));
        stocks.saveAllAndFlush(List.of(stock(SKU_ID, true, 0), stock(STOPPED_SKU_ID, true, 0)));
    }

    @AfterEach
    void tearDown() {
        cleanUp();
    }

    @Test
    void soldOutToAvailableAdjustmentWritesOneTriggerPerSubscriberAndDeletesSubscriptions() throws Exception {
        assertThat(subscribe(PRODUCT_ID, SKU_ID)).hasStatusOk();
        long subscriptionId = subscriptions.findByMemberIdAndSkuId(TestTokens.MEMBER_ID, SKU_ID).orElseThrow().getId();

        assertThat(adjust(SKU_ID, "{\"quantity\":5,\"expectedQuantity\":0,\"reason\":\"RESTOCK\"}")).hasStatusOk();

        List<OutboxEntity> rows = triggerRows();
        assertThat(rows).hasSize(1);
        OutboxEntity row = rows.getFirst();
        assertThat(row.getAggregateId()).isEqualTo(String.valueOf(TestTokens.MEMBER_ID));
        assertThat(row.getEventType()).isEqualTo("marketing-trigger");
        assertThat(row.getSchemaVersion()).isOne();
        JsonNode payload = JSON.readTree(row.getPayload()).at("/payload");
        assertThat(payload.at("/scenario").asString()).isEqualTo("RESTOCK");
        assertThat(payload.at("/memberId").asString()).isEqualTo(String.valueOf(TestTokens.MEMBER_ID));
        assertThat(payload.at("/subjectKey").asString()).isEqualTo("sku:" + SKU_ID + ":s:" + subscriptionId);
        assertThat(payload.at("/occurredAt").isMissingNode()).isFalse();
        assertThat(row.getPayload()).doesNotContain("재입고 트리거 상품");
        assertThat(subscriptions.findByMemberIdAndSkuId(TestTokens.MEMBER_ID, SKU_ID)).as("발행한 신청은 지운다").isEmpty();
    }

    @Test
    void adjustmentsThatAreNotSoldOutToAvailableDoNotTrigger() throws Exception {
        assertThat(subscribe(PRODUCT_ID, SKU_ID)).hasStatusOk();

        assertThat(adjust(SKU_ID, "{\"quantity\":0,\"expectedQuantity\":0,\"reason\":\"RECOUNT\",\"memo\":\"그대로\"}")).hasStatusOk();
        assertThat(triggerRows()).as("품절 → 품절").isEmpty();
        assertThat(adjust(SKU_ID, "{\"quantity\":3,\"expectedQuantity\":0,\"reason\":\"RECOUNT\"}")).hasStatusOk();
        assertThat(triggerRows()).as("실사로 품절 → 판매 가능도 재입고다").hasSize(1);

        assertThat(subscribe(PRODUCT_ID, SKU_ID)).as("판매 가능이라 새 신청은 거절").hasStatus(409);
        assertThat(adjust(SKU_ID, "{\"quantity\":4,\"expectedQuantity\":3,\"reason\":\"RESTOCK\"}")).hasStatusOk();
        assertThat(triggerRows()).as("판매 가능 → 판매 가능").hasSize(1);
    }

    @Test
    void switchingSoldOutSkuToUnlimitedAlsoTriggers() throws Exception {
        assertThat(subscribe(PRODUCT_ID, SKU_ID)).hasStatusOk();

        assertThat(adjust(SKU_ID, "{\"stockManaged\":false,\"reason\":\"MANAGEMENT_CHANGE\"}")).hasStatusOk();

        assertThat(triggerRows()).hasSize(1);
    }

    @Test
    void stoppedProductKeepsSubscriptionWithoutTrigger() throws Exception {
        assertThat(subscribe(STOPPED_PRODUCT_ID, STOPPED_SKU_ID)).hasStatusOk();
        jdbc.update("update product.product set sale_status = 'STOP_SELLING' where id = ?", STOPPED_PRODUCT_ID);

        assertThat(adjust(STOPPED_SKU_ID, "{\"quantity\":5,\"expectedQuantity\":0,\"reason\":\"RESTOCK\"}")).hasStatusOk();

        assertThat(triggerRows()).isEmpty();
        assertThat(subscriptions.findByMemberIdAndSkuId(TestTokens.MEMBER_ID, STOPPED_SKU_ID)).as("판매를 다시 열면 그때 보낸다").isPresent();
    }

    private List<OutboxEntity> triggerRows() {
        return outbox.findAll().stream().filter(row -> row.getAggregateType().equals("restock-alert")).toList();
    }

    private void cleanUp() {
        jdbc.update("delete from product.outbox where aggregate_type = 'restock-alert'");
        jdbc.update("delete from product.restock_alert_subscription");
        for (long skuId : List.of(SKU_ID, STOPPED_SKU_ID)) {
            jdbc.update("delete from product.stock_adjustment_history where sku_id = ?", skuId);
            stocks.deleteById(skuId);
            skus.deleteById(skuId);
        }
        products.deleteById(PRODUCT_ID);
        products.deleteById(STOPPED_PRODUCT_ID);
    }

    private MvcTestResult subscribe(long productId, long skuId) {
        return mvc.method(HttpMethod.PUT).uri("/api/v1/products/" + productId + "/restock-alerts/" + skuId)
            .header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.CUSTOMER)).exchange();
    }

    private MvcTestResult adjust(long skuId, String body) {
        return mvc.method(HttpMethod.PATCH).uri("/api/v1/admin/stocks/" + skuId).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.ADMIN))
            .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }

    private static ProductEntity product(long id) {
        return ProductEntity.builder().id(id).categoryId(1L).name("재입고 트리거 상품").saleStatus(SaleStatus.ON_SALE).visible(true)
            .salePriceAmount(1000).salePriceCurrency(CurrencyCode.KRW).build();
    }

    private static SkuEntity sku(long id, long productId) {
        return SkuEntity.builder().id(id).productId(productId).optionValueKey(String.valueOf(id)).additionalPriceCurrency(CurrencyCode.KRW)
            .saleStatus(SaleStatus.ON_SALE).build();
    }

    private static StockEntity stock(long skuId, boolean managed, long available) {
        return StockEntity.builder().skuId(skuId).stockManaged(managed).availableQuantity(available).build();
    }
}
