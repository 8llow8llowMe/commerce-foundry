package com.commercefoundry;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.SkuEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.StockEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.SkuRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.StockRepository;
import com.commercefoundry.domainlayer.product.application.port.out.PriceBookRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.ProductCurrencyPrice;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.domainlayer.product.domain.model.SkuCurrencyPrice;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.stream.StreamSupport;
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
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 공개 enum 문구와 어드민·서비스 간 기본 문구를 같은 합성 카탈로그의 HTTP 응답에서 비교한다. */
@SpringBootTest(properties = {"store.media.public-base-url=https://cdn.example.com/media/", "store.features.preorder=true", "store.features.looks=true"})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class PublicCatalogLocalizedEnumIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final long PRODUCT = 39_101L;
    private static final long SKU = 39_102L;
    private static final String PUBLIC_PRODUCT = "/api/v1/products/" + PRODUCT;
    private static final String ADMIN_PRODUCT = "/api/v1/admin/products/" + PRODUCT;
    private static final String PUBLIC_DISPLAY = "/api/v1/displays/main";
    private static final String ADMIN_DISPLAY = "/api/v1/admin/displays";
    private static final String ENGLISH = "en-GB";
    private static final String KOREAN = "ko-KR";

    @Autowired MockMvcTester mvc;
    @Autowired ProductRepository products;
    @Autowired SkuRepository skus;
    @Autowired StockRepository stock;
    @Autowired PriceBookRepositoryPort prices;
    @Autowired EntityManager em;

    @BeforeEach
    void seedCatalogProduct() {
        products.save(ProductEntity.builder().id(PRODUCT).categoryId(10L).name("합성 상품").saleStatus(SaleStatus.ON_SALE).visible(true)
            .salePriceAmount(39_000).salePriceCurrency(KRW).listPriceAmount(60_000L).listPriceCurrency(KRW).build());
        skus.save(SkuEntity.builder().id(SKU).productId(PRODUCT).optionValueKey("").additionalPriceAmount(0).additionalPriceCurrency(KRW)
            .saleStatus(SaleStatus.ON_SALE).build());
        stock.save(StockEntity.builder().skuId(SKU).stockManaged(true).availableQuantity(0).build());
    }

    @Test
    void displayAndLookCardsTranslateSoldOutButPreviewAndInternalKeepKorean() {
        var createdLook = admin(HttpMethod.POST, "/api/v1/admin/looks", """
            {"title":"합성 룩", "description":"룩 원문", "visible":true,
             "image":{"url":"https://cdn.example.com/media/look.jpg"}, "productIds":["%d"]}
            """.formatted(PRODUCT), null);
        assertThat(createdLook).hasStatus(HttpStatus.CREATED);
        String lookId = data(createdLook).path("lookId").asString();
        String pick = """
            {"sectionType":"PRODUCT_PICK", "title":"섹션 원문", "visible":true, "items":[{"itemType":"PRODUCT", "productId":"%d"}]}
            """.formatted(PRODUCT);
        String look = """
            {"sectionType":"LOOK", "title":"룩 섹션", "visible":true, "items":[{"itemType":"LOOK", "lookId":"%s"}]}
            """.formatted(lookId);
        assertThat(admin(HttpMethod.POST, ADMIN_DISPLAY + "/sections", pick, null)).hasStatus(HttpStatus.CREATED);
        assertThat(admin(HttpMethod.POST, ADMIN_DISPLAY + "/sections", look, null)).hasStatus(HttpStatus.CREATED);

        JsonNode korean = publicBody(PUBLIC_DISPLAY, KOREAN);
        JsonNode english = publicBody(PUBLIC_DISPLAY, ENGLISH);
        String pickType = "/sections/0/sectionType";
        String lookType = "/sections/1/sectionType";
        String directCard = "/sections/0/items/0/product";
        String nestedCard = "/sections/1/items/0/look/products/0";
        assertMetadata(korean.at(pickType), "PRODUCT_PICK", "상품 픽", "운영자가 고른 상품 묶음입니다.");
        assertMetadata(english.at(pickType), "PRODUCT_PICK", "Product pick", "A curated selection of products.");
        assertMetadata(korean.at(lookType), "LOOK", "룩", "등록된 룩의 화보와 구성 상품을 보여 줍니다.");
        assertMetadata(english.at(lookType), "LOOK", "Look", "A styled look with its photos and the products in it.");
        assertThat(english.at("/sections/0/title").asString()).isEqualTo("섹션 원문");
        assertThat(english.at("/sections/0/items/0/itemType").asString()).isEqualTo("PRODUCT");
        assertThat(english.at("/sections/1/items/0/itemType").asString()).isEqualTo("LOOK");
        for (String path : new String[]{directCard, nestedCard}) {
            assertSoldOut(korean.at(path), false);
            assertSoldOut(english.at(path), true);
            assertThat(english.at(path + "/name").asString()).isEqualTo("합성 상품");
            assertThat(english.at(path + "/salePrice")).isEqualTo(JSON.createObjectNode().put("amount", 39_000).put("currency", "KRW"));
            assertThat(english.at(path + "/listPrice")).isEqualTo(JSON.createObjectNode().put("amount", 60_000).put("currency", "KRW"));
        }
        assertOnlyEnumTextChanges(korean, english, pickType, lookType, directCard + "/saleStatus", nestedCard + "/saleStatus");
        assertThat(publicBody(PUBLIC_DISPLAY, null)).isEqualTo(korean);
        assertThat(publicBody(PUBLIC_DISPLAY, "fr-FR")).isEqualTo(korean);

        assertLookTranslation("/api/v1/looks", "/contents/0");
        assertLookTranslation("/api/v1/looks/" + lookId, "");
        assertLookTranslation(PUBLIC_PRODUCT + "/looks", "/looks/0");
        assertThat(publicBody("/api/v1/looks/" + lookId, ENGLISH).path("description").asString()).isEqualTo("룩 원문");

        var preview = admin(HttpMethod.POST, ADMIN_DISPLAY + "/preview", "{\"sections\":[" + pick + "," + look + "]}", ENGLISH);
        assertThat(preview).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        JsonNode previewData = data(preview);
        assertThat(previewData.at(pickType)).isEqualTo(korean.at(pickType));
        assertThat(previewData.at(lookType)).isEqualTo(korean.at(lookType));
        assertThat(previewData.at(directCard)).isEqualTo(korean.at(directCard));
        assertThat(previewData.at(nestedCard)).isEqualTo(korean.at(nestedCard));

        JsonNode internal = internalSku(ENGLISH);
        assertThat(internal).isEqualTo(internalSku(KOREAN));
        assertSoldOut(internal, false);
        assertThat(internal.path("purchasable").isBoolean()).isTrue();
        assertThat(internal.path("purchasable").asBoolean()).isFalse();
        assertThat(internal.path("salePrice")).isEqualTo(english.at(directCard + "/salePrice"));
        em.flush();
        em.clear();
        assertThat(stock.findById(SKU).orElseThrow().getAvailableQuantity()).isZero();
    }

    @Test
    void listAndCuratedCardsKeepTheSameBaseCurrencyAndLegacyPrices() {
        long usdProduct = 39_201L;
        long usdSku = 39_202L;
        products.save(ProductEntity.builder().id(usdProduct).categoryId(10L).name("합성 달러 상품")
            .saleStatus(SaleStatus.ON_SALE).visible(true)
            .salePriceAmount(1_237).salePriceCurrency(USD).listPriceAmount(2_000L).listPriceCurrency(USD).build());
        skus.save(SkuEntity.builder().id(usdSku).productId(usdProduct).optionValueKey("")
            .additionalPriceAmount(0).additionalPriceCurrency(USD).saleStatus(SaleStatus.ON_SALE).build());

        // 기준통화 행이 없거나 호환 값과 어긋나는 합성 픽스처로 D9의 카드 가격 출처를 구분한다.
        var ledgerProducts = List.of(
            new ProductCurrencyPrice(39_301, PRODUCT, Money.of(333, USD), null),
            new ProductCurrencyPrice(39_302, usdProduct, Money.of(88_800, KRW), null),
            new ProductCurrencyPrice(39_303, usdProduct, Money.of(2_501, USD), Money.of(3_000, USD)));
        var ledgerSkus = List.of(
            new SkuCurrencyPrice(39_304, SKU, Money.zero(USD)),
            new SkuCurrencyPrice(39_305, usdSku, Money.zero(KRW)),
            new SkuCurrencyPrice(39_306, usdSku, Money.zero(USD)));
        prices.insertAll(ledgerProducts, ledgerSkus);
        em.flush();
        em.clear();

        var createdLook = admin(HttpMethod.POST, "/api/v1/admin/looks", """
            {"title":"합성 추천 룩", "visible":true,
             "image":{"url":"https://cdn.example.com/media/look.jpg"}, "productIds":["%d","%d"]}
            """.formatted(usdProduct, PRODUCT), null);
        assertThat(createdLook).hasStatus(HttpStatus.CREATED);
        String lookId = data(createdLook).path("lookId").asString();
        var createdPick = admin(HttpMethod.POST, ADMIN_DISPLAY + "/sections", """
            {"sectionType":"PRODUCT_PICK", "title":"합성 추천", "visible":true,
             "items":[{"itemType":"PRODUCT","productId":"%d"},{"itemType":"PRODUCT","productId":"%d"}]}
            """.formatted(usdProduct, PRODUCT), null);
        assertThat(createdPick).hasStatus(HttpStatus.CREATED);

        for (String language : List.of(KOREAN, ENGLISH)) {
            JsonNode listed = publicBody("/api/v1/products?size=100", language).path("contents");
            JsonNode usdCard = catalogCard(listed, usdProduct);
            JsonNode krwCard = catalogCard(listed, PRODUCT);
            assertCardPrice(usdCard, USD, 1_237, 2_000, 38);
            assertCardPrice(krwCard, KRW, 39_000, 60_000, 35);

            JsonNode picks = publicBody(PUBLIC_DISPLAY, language).at("/sections/0/items");
            assertThat(picks.size()).isEqualTo(2);
            assertThat(picks.at("/0/product")).isEqualTo(usdCard);
            assertThat(picks.at("/1/product")).isEqualTo(krwCard);

            JsonNode look = publicBody(PUBLIC_PRODUCT + "/looks", language).at("/looks/0");
            assertThat(look.path("lookId").asString()).isEqualTo(lookId);
            assertThat(look.path("products")).isEqualTo(JSON.createArrayNode().add(usdCard).add(krwCard));
        }

        assertThat(prices.findProductPrices(List.of(PRODUCT, usdProduct))).containsExactlyInAnyOrderElementsOf(ledgerProducts);
        assertThat(prices.findSkuPrices(List.of(SKU, usdSku))).containsExactlyInAnyOrderElementsOf(ledgerSkus);
    }

    private static JsonNode catalogCard(JsonNode cards, long productId) {
        return StreamSupport.stream(cards.spliterator(), false)
            .filter(card -> card.path("productId").asString().equals(Long.toString(productId)))
            .findFirst().orElseThrow();
    }

    private static void assertCardPrice(JsonNode card, CurrencyCode currency, int salePrice, int listPrice, int discountRate) {
        assertThat(card.path("salePrice")).isEqualTo(JSON.createObjectNode().put("amount", salePrice).put("currency", currency.name()));
        assertThat(card.path("listPrice")).isEqualTo(JSON.createObjectNode().put("amount", listPrice).put("currency", currency.name()));
        assertThat(card.path("discountRate").asInt()).isEqualTo(discountRate);
        assertThat(card.path("hasOptionSurcharge").isBoolean()).isTrue();
        assertThat(card.path("hasOptionSurcharge").asBoolean()).isFalse();
    }

    @Test
    void sizeChartLocalizesBothUnitsWithoutChangingMeasurementsOrStoredCopy() {
        var created = admin(HttpMethod.POST, "/api/v1/admin/size-chart-templates", """
            {"name":"합성 상의", "baseUnit":"CM", "columns":[{"name":"가슴", "description":"측정 위치", "displayOrder":0}]}
            """, null);
        assertThat(created).hasStatus(HttpStatus.CREATED);
        JsonNode template = data(created);
        var saved = admin(HttpMethod.PUT, ADMIN_PRODUCT + "/size-chart", """
            {"templateId":"%s", "note":"치수 안내", "rows":[{"sizeLabel":"S", "displayOrder":0,
             "cells":[{"columnId":"%s", "value":50.8}]}]}
            """.formatted(template.path("templateId").asString(), template.at("/columns/0/columnId").asString()), null);
        assertThat(saved).hasStatusOk();

        String path = PUBLIC_PRODUCT + "/size-chart?unit=INCH";
        JsonNode korean = publicBody(path, KOREAN);
        JsonNode english = publicBody(path, "en");
        assertMetadata(korean.path("baseUnit"), "CM", "센티미터", "치수를 센티미터로 둡니다.");
        assertMetadata(english.path("baseUnit"), "CM", "Centimeters", "Measurements are shown in centimeters.");
        assertMetadata(korean.path("displayUnit"), "INCH", "인치", "치수를 인치로 둡니다.");
        assertMetadata(english.path("displayUnit"), "INCH", "Inches", "Measurements are shown in inches.");
        assertThat(english.path("templateName").asString()).isEqualTo("합성 상의");
        assertThat(english.at("/columns/0/name").asString()).isEqualTo("가슴");
        assertThat(english.at("/columns/0/description").asString()).isEqualTo("측정 위치");
        assertThat(english.path("note").asString()).isEqualTo("치수 안내");
        assertMeasurement(english, "20");
        assertOnlyEnumTextChanges(korean, english, "/baseUnit", "/displayUnit");
        assertThat(publicBody(path, "")).isEqualTo(korean);
        assertThat(publicBody(path, null)).isEqualTo(korean);
        assertThat(publicBody(path, "fr-FR")).isEqualTo(korean);

        var admin = admin(HttpMethod.GET, ADMIN_PRODUCT + "/size-chart", null, ENGLISH);
        assertThat(admin).hasStatusOk();
        assertThat(data(admin).path("baseUnit")).isEqualTo(korean.path("baseUnit"));
        assertMeasurement(data(admin), "50.8");
    }

    @Test
    void nonEmptyProductContentBlockLocalizesItsTypeAndKeepsKoreanFallback() {
        var saved = admin(HttpMethod.PUT, ADMIN_PRODUCT + "/content-blocks", """
            {"version":0, "blocks":[{"type":"CRAFT", "title":"작업 이야기", "bodyHtml":"<p>합성 본문</p>", "imageIds":[]}]}
            """, null);
        assertThat(saved).hasStatusOk();
        String type = "/contentBlocks/0/type";
        JsonNode english = publicBody(PUBLIC_PRODUCT, ENGLISH);
        JsonNode korean = publicBody(PUBLIC_PRODUCT, null);
        assertMetadata(english.at(type), "CRAFT", "Craftsmanship", "How this piece is made.");
        assertMetadata(korean.at(type), "CRAFT", "제작 공정", "옷이 만들어지는 과정을 소개합니다.");
        assertThat(english.at("/contentBlocks/0/title").asString()).isEqualTo("작업 이야기");
        assertThat(english.at("/contentBlocks/0/bodyHtml").asString()).isEqualTo("<p>합성 본문</p>");
        assertOnlyEnumTextChanges(korean.at("/contentBlocks/0"), english.at("/contentBlocks/0"), "/type");

        var admin = admin(HttpMethod.GET, ADMIN_PRODUCT, null, ENGLISH);
        assertThat(admin).hasStatusOk();
        assertThat(data(admin).at(type)).isEqualTo(korean.at(type));
    }

    private void assertLookTranslation(String path, String look) {
        JsonNode korean = publicBody(path, KOREAN);
        JsonNode english = publicBody(path, ENGLISH);
        String card = look + "/products/0";
        assertSoldOut(korean.at(card), false);
        assertSoldOut(english.at(card), true);
        assertThat(english.at(look + "/title").asString()).isEqualTo("합성 룩");
        assertOnlyEnumTextChanges(korean, english, card + "/saleStatus");
        assertThat(publicBody(path, null)).isEqualTo(korean);
        assertThat(publicBody(path, "fr-FR")).isEqualTo(korean);
    }

    private static void assertSoldOut(JsonNode card, boolean english) {
        assertMetadata(card.path("saleStatus"), "SOLD_OUT", english ? "Sold out" : "품절",
            english ? "This item is out of stock." : "재고가 모두 소진되었습니다.");
    }

    private static void assertMeasurement(JsonNode chart, String expected) {
        JsonNode value = chart.at("/rows/0/cells/0/value");
        assertThat(value.isNumber()).isTrue();
        assertThat(value.decimalValue()).isEqualByComparingTo(expected);
    }

    private static void assertMetadata(JsonNode actual, String code, String name, String description) {
        assertThat(actual).isEqualTo(JSON.createObjectNode().put("code", code).put("name", name).put("description", description));
    }

    private static void assertOnlyEnumTextChanges(JsonNode korean, JsonNode english, String... metadataPointers) {
        JsonNode expected = english.deepCopy();
        for (String pointer : metadataPointers) {
            ObjectNode metadata = (ObjectNode) expected.at(pointer);
            metadata.set("name", korean.at(pointer).path("name"));
            metadata.set("description", korean.at(pointer).path("description"));
        }
        assertThat(korean).isEqualTo(expected);
    }

    private JsonNode publicBody(String path, String language) {
        var request = mvc.get().uri(path);
        if (language != null) {
            request.header(HttpHeaders.ACCEPT_LANGUAGE, language);
        }
        var result = request.exchange();
        assertThat(result).as(path).hasStatusOk();
        assertThat(result.getResponse().getHeaders(HttpHeaders.VARY)).as(path)
            .flatExtracting(header -> Arrays.stream(header.split(",")).map(String::trim).toList())
            .anyMatch(HttpHeaders.ACCEPT_LANGUAGE::equalsIgnoreCase);
        return data(result);
    }

    private JsonNode internalSku(String language) {
        var result = mvc.get().uri("/internal/v1/skus?ids=" + SKU)
            .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer("order-service", "product-service"))
            .header(HttpHeaders.ACCEPT_LANGUAGE, language).exchange();
        assertThat(result).hasStatusOk();
        return data(result).at("/skus/0");
    }

    private MvcTestResult admin(HttpMethod method, String path, String body, String language) {
        var request = mvc.method(method).uri(path)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.ADMIN).tokenValue());
        if (language != null) {
            request.header(HttpHeaders.ACCEPT_LANGUAGE, language);
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return request.exchange();
    }

    private static JsonNode data(MvcTestResult result) {
        return JSON.readTree(result.getResponse().getContentAsByteArray()).path("dataBody");
    }
}
