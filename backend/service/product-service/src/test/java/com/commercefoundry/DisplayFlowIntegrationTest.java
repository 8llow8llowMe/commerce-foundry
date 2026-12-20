package com.commercefoundry;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.display.adapter.out.persistence.entity.DisplayItemEntity;
import com.commercefoundry.domainlayer.display.adapter.out.persistence.entity.DisplaySectionEntity;
import com.commercefoundry.domainlayer.display.adapter.out.persistence.repository.DisplayItemRepository;
import com.commercefoundry.domainlayer.display.adapter.out.persistence.repository.DisplaySectionRepository;
import com.commercefoundry.domainlayer.display.domain.model.DisplayItemType;
import com.commercefoundry.domainlayer.display.domain.model.DisplaySectionType;
import com.commercefoundry.domainlayer.look.adapter.out.persistence.repository.LookItemRepository;
import com.commercefoundry.domainlayer.look.adapter.out.persistence.repository.LookRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductImageEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductPriceEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.SkuEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.SkuPriceEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductImageRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductPriceRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.SkuPriceRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.SkuRepository;
import com.commercefoundry.domainlayer.product.domain.model.ImageType;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 메인 전시 어드민 쓰기 → 고객 메인 조회를 실제 빈 구성(Facade · Processor · 어댑터 · H2)으로 잇는다 — 매퍼 · 잠금 조회 · 아이템 bulk 삭제 뒤 같은 순서 번호로 다시 넣기
 * (유니크 키와 flush 순서) · 노출 필터 · 숨긴 상품 제외를 본다. 엔진 고유 동작(check 제약 · 잠금 대기)은 PostgreSQL 리포지토리 테스트가 본다.
 */
@SpringBootTest(properties = {
    "store.media.public-base-url=https://cdn.example.com/media/", "store.features.preorder=true",
    "store.features.looks=true", "store.selectable-currencies=USD"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
class DisplayFlowIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ADMIN_PATH = "/api/v1/admin/displays/sections";
    private static final long VISIBLE_PRODUCT = 9_001L;
    private static final long HIDDEN_PRODUCT = 9_002L;
    private static final long OTHER_PRODUCT = 9_003L;

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private SkuRepository skuRepository;

    @Autowired
    private ProductPriceRepository productPriceRepository;

    @Autowired
    private SkuPriceRepository skuPriceRepository;

    @Autowired
    private ProductImageRepository productImageRepository;

    @Autowired
    private DisplaySectionRepository displaySectionRepository;

    @Autowired
    private DisplayItemRepository displayItemRepository;

    @Autowired
    private LookRepository lookRepository;

    @Autowired
    private LookItemRepository lookItemRepository;

    @BeforeEach
    void setUp() {
        productRepository.saveAll(List.of(product(VISIBLE_PRODUCT, true), product(HIDDEN_PRODUCT, false), product(OTHER_PRODUCT, true)));
    }

    @AfterEach
    void tearDown() {
        lookItemRepository.deleteAllInBatch();
        lookRepository.deleteAllInBatch();
        displayItemRepository.deleteAllInBatch();
        displaySectionRepository.deleteAllInBatch();
        skuPriceRepository.deleteAllByIdInBatch(List.of(9_401L));
        productPriceRepository.deleteAllByIdInBatch(List.of(9_301L, 9_302L));
        skuRepository.deleteAllById(List.of(9_101L, 9_102L));
        productImageRepository.deleteAllById(List.of(9_201L, 9_202L));
        productRepository.deleteAllById(List.of(VISIBLE_PRODUCT, HIDDEN_PRODUCT, OTHER_PRODUCT));
    }

    @Test
    @DisplayName("생성 · 교체 · 순서 변경 · 삭제가 고객 메인에 그대로 보이고, 숨긴 상품은 고객 메인에서만 빠진다")
    void adminWritesShowOnMain() {
        String story = id(post("{\"sectionType\": \"STORY\", \"title\": \"이야기\", \"visible\": true, \"items\": []}"));
        String pick = id(post("""
            {"sectionType": "PRODUCT_PICK", "title": "픽", "visible": true, "items": [
              {"itemType": "PRODUCT", "productId": "%d"}, {"itemType": "PRODUCT", "productId": "%d"}]}
            """.formatted(VISIBLE_PRODUCT, HIDDEN_PRODUCT)));
        String hero = id(post("""
            {"sectionType": "HERO", "visible": true, "items": [
              {"itemType": "MEDIA", "media": {"mediaType": "IMAGE", "pcUrl": "https://cdn.example.com/media/displays/hero.jpg"}}]}
            """));
        post("{\"sectionType\": \"STORY\", \"visible\": false, \"items\": []}");

        JsonNode main = body(mvc.get().uri("/api/v1/displays/main").exchange());
        JsonNode sections = main.at("/dataBody/sections");
        assertThat(sections.size()).as("숨긴 섹션은 빠진다").isEqualTo(3);
        assertThat(sections.get(0).at("/sectionId").asString()).isEqualTo(story);
        assertThat(sections.get(1).at("/items").size()).as("숨긴 상품은 빠진다").isEqualTo(1);
        assertThat(sections.get(1).at("/items/0/product/productId").asString()).isEqualTo(String.valueOf(VISIBLE_PRODUCT));
        assertThat(sections.get(1).at("/items/0/product/salePrice/amount").asLong()).isEqualTo(39_000L);
        assertThat(sections.get(2).at("/items/0/media/pcUrl").asString()).isEqualTo("https://cdn.example.com/media/displays/hero.jpg");

        MvcTestResult replaced = exchange("PUT", ADMIN_PATH + "/" + pick, """
            {"sectionType": "PRODUCT_PICK", "title": "바뀐 픽", "visible": true, "items": [
              {"itemType": "PRODUCT", "productId": "%d"}, {"itemType": "PRODUCT", "productId": "%d"}]}
            """.formatted(OTHER_PRODUCT, VISIBLE_PRODUCT));
        assertThat(replaced).as("같은 순서 번호로 다시 넣어도 유니크 키에 걸리지 않는다").hasStatusOk();
        assertThat(body(replaced).at("/dataBody/items/0/product/productId").asString()).isEqualTo(String.valueOf(OTHER_PRODUCT));
        assertThat(body(replaced).has("displayOrder")).as("노출 순서는 어드민 응답에 내지 않는다(#305) — 배열 순서로 전달한다").isFalse();
        assertThat(body(replaced).at("/dataBody").has("displayOrder")).isFalse();

        JsonNode adminSections = body(exchange("GET", ADMIN_PATH, null)).at("/dataBody/sections");
        assertThat(adminSections.get(1).at("/sectionId").asString()).as("교체는 순서를 지킨다 — 목록에서 그대로 두 번째").isEqualTo(pick);
        String hidden = adminSections.get(3).at("/sectionId").asString();
        assertThat(adminSections.get(3).at("/liveStatus/code").asString()).as("숨긴 섹션").isEqualTo("HIDDEN");
        assertThat(adminSections.get(0).at("/liveStatus/code").asString()).isEqualTo("LIVE");
        assertThat(adminSections.get(1).at("/items/0/itemType/code").asString()).isEqualTo("PRODUCT");
        assertThat(adminSections.get(1).at("/items/0").has("itemId")).as("아이템 아이디는 내지 않는다").isFalse();
        MvcTestResult reordered = exchange("PATCH", ADMIN_PATH + "/order", "{\"sectionIds\": [\"%s\", \"%s\", \"%s\", \"%s\"]}".formatted(hero, pick, story, hidden));
        assertThat(reordered).hasStatusOk();
        assertThat(body(reordered).at("/dataBody/sections/0/sectionId").asString()).isEqualTo(hero);

        assertThat(exchange("DELETE", ADMIN_PATH + "/" + hero, null)).hasStatusOk();
        assertThat(exchange("DELETE", ADMIN_PATH + "/" + hero, null)).hasStatus(HttpStatus.NOT_FOUND);
        JsonNode afterDelete = body(mvc.get().uri("/api/v1/displays/main").exchange()).at("/dataBody/sections");
        assertThat(afterDelete.size()).isEqualTo(2);
        assertThat(afterDelete.get(0).at("/sectionId").asString()).isEqualTo(pick);
        assertThat(afterDelete.get(0).at("/title").asString()).isEqualTo("바뀐 픽");
    }

    @Test
    @DisplayName("노출 시각 — 나노초만 다른 시작 · 종료는 400 · PRODUCT_051, 연도 9999 초과는 400 · PRODUCT_165, 저장한 시각은 마이크로초로 잘린다")
    void periodPrecisionAndRange() {
        MvcTestResult nanosOnly = exchange("POST", ADMIN_PATH, """
            {"sectionType": "STORY", "visible": true, "startAt": "2026-11-01T00:00:00.000000001Z", "endAt": "2026-11-01T00:00:00.000000002Z", "items": []}
            """);
        MvcTestResult yearTooLate = exchange("POST", ADMIN_PATH, """
            {"sectionType": "STORY", "visible": true, "endAt": "+10000-01-01T00:00:00Z", "items": []}
            """);
        MvcTestResult truncated = exchange("POST", ADMIN_PATH, """
            {"sectionType": "STORY", "visible": true, "startAt": "2026-11-01T00:00:00.123456789Z", "endAt": "9999-12-31T23:59:59.999999Z", "items": []}
            """);

        assertThat(nanosOnly).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(body(nanosOnly).at("/dataHeader/resultCode").asString()).isEqualTo("PRODUCT_051");
        assertThat(yearTooLate).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(body(yearTooLate).at("/dataHeader/resultCode").asString()).isEqualTo("PRODUCT_165");
        assertThat(truncated).hasStatus(HttpStatus.CREATED);
        assertThat(body(truncated).at("/dataBody/startAt").asString()).isEqualTo("2026-11-01T00:00:00.123456Z");
        assertThat(displaySectionRepository.count()).isOne();
    }

    @Test
    @DisplayName("없는 상품은 400 · PRODUCT_050, 저장소 밖 미디어 주소는 400 · PRODUCT_054 이고 아무것도 저장하지 않는다")
    void rejectsUnknownProductAndForeignMedia() {
        MvcTestResult unknown = exchange("POST", ADMIN_PATH, "{\"sectionType\": \"PRODUCT_PICK\", \"visible\": true, \"items\": [{\"itemType\": \"PRODUCT\", \"productId\": 1}]}");
        MvcTestResult foreign = exchange("POST", ADMIN_PATH, """
            {"sectionType": "HERO", "visible": true, "items": [{"itemType": "MEDIA", "media": {"mediaType": "IMAGE", "pcUrl": "https://evil.example.com/a.jpg"}}]}
            """);

        assertThat(unknown).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(body(unknown).at("/dataHeader/resultCode").asString()).isEqualTo("PRODUCT_050");
        assertThat(foreign).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(body(foreign).at("/dataHeader/resultCode").asString()).isEqualTo("PRODUCT_054");
        assertThat(body(foreign).at("/dataHeader/resultMessage").asString()).doesNotContain("cdn.example.com");
        assertThat(displaySectionRepository.count()).isZero();
    }

    @Test
    @DisplayName("미리보기는 저장 메인과 ID 외 전체 JSON 값이 같고 기존 섹션 · 아이템 · 순서를 바꾸지 않는다")
    void previewMatchesSavedMainWithoutChangingDatabase() {
        // @BeforeEach 가 저장한 행(버전 0)을 덮어쓴다 — 버전이 null 이면 Spring Data 가 새 행으로 보고 persist 해 PK 가 겹친다
        productRepository.save(ProductEntity.builder().id(VISIBLE_PRODUCT).categoryId(10L).name("할인 프리오더")
            .saleStatus(SaleStatus.ON_SALE).visible(true).salePriceAmount(39_000).salePriceCurrency(KRW)
            .listPriceAmount(60_000L).listPriceCurrency(KRW).customOrder(true).preorder(true).version(0L).build());
        skuRepository.saveAll(List.of(
            SkuEntity.builder().id(9_101L).productId(VISIBLE_PRODUCT).optionValueKey("1").additionalPriceAmount(1000)
                .additionalPriceCurrency(KRW).saleStatus(SaleStatus.ON_SALE).build(),
            SkuEntity.builder().id(9_102L).productId(VISIBLE_PRODUCT).optionValueKey("2").additionalPriceAmount(3000)
                .additionalPriceCurrency(KRW).saleStatus(SaleStatus.ON_SALE).build()
        ));
        productImageRepository.saveAll(List.of(
            ProductImageEntity.builder().id(9_201L).productId(VISIBLE_PRODUCT).imageType(ImageType.THUMBNAIL)
                .url("https://cdn.example.com/media/thumb.jpg").width(800).height(1000).altText("대표").displayOrder(0).build(),
            ProductImageEntity.builder().id(9_202L).productId(VISIBLE_PRODUCT).imageType(ImageType.GALLERY)
                .url("https://cdn.example.com/media/hover.jpg").width(800).height(1000).altText("두 번째").displayOrder(1).build()
        ));
        String story = """
            {"sectionType":"STORY","title":"  이야기  ","body":"본문","linkUrl":"/products","linkLabel":"보기","visible":true,"items":[]}
            """;
        var createdLook = exchange("POST", "/api/v1/admin/looks", """
            {"title":"통합 룩","visible":true,"image":{"url":"https://cdn.example.com/media/look.jpg"},
             "productIds":["%d","%d"]}
            """.formatted(VISIBLE_PRODUCT, HIDDEN_PRODUCT));
        assertThat(createdLook).hasStatus(HttpStatus.CREATED);
        String lookId = body(createdLook).at("/dataBody/lookId").asString();
        String look = """
            {"sectionType":"LOOK","title":"룩","visible":true,"items":[{"itemType":"LOOK","lookId":"%s"}]}
            """.formatted(lookId);
        String hidden = "{\"sectionType\":\"STORY\",\"visible\":false,\"items\":[]}";
        String future = "{\"sectionType\":\"STORY\",\"visible\":true,\"startAt\":\"9999-01-01T00:00:00Z\",\"items\":[]}";
        String ended = "{\"sectionType\":\"STORY\",\"visible\":true,\"endAt\":\"2000-01-01T00:00:00Z\",\"items\":[]}";
        String emptyPick = "{\"sectionType\":\"PRODUCT_PICK\",\"visible\":true,\"items\":[{\"itemType\":\"PRODUCT\",\"productId\":%d}]}".formatted(HIDDEN_PRODUCT);
        List<String> drafts = List.of(story, hidden, look, future, ended, emptyPick);
        drafts.forEach(this::post);
        var sectionsBefore = displaySectionRepository.findAll();
        var itemsBefore = displayItemRepository.findAll();
        JsonNode mainBefore = body(mvc.get().uri("/api/v1/displays/main").exchange()).at("/dataBody");

        MvcTestResult preview = exchange("POST", "/api/v1/admin/displays/preview", "{\"sections\":[" + String.join(",", drafts) + "]}");

        assertThat(preview).hasStatusOk();
        assertThat(preview.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        JsonNode previewBody = body(preview).at("/dataBody");
        assertThat(previewBody.at("/sections/1/sectionId").asString()).isEqualTo("preview-section-2");
        assertThat(previewBody.at("/sections/1/items/0/itemId").asString()).isEqualTo("preview-item-60");
        assertThat(previewBody.at("/sections/2/items").size()).isZero();
        JsonNode card = previewBody.at("/sections/1/items/0/look/products/0");
        assertThat(card.at("/salePrice/amount").asLong()).isEqualTo(40_000L);
        assertThat(card.at("/listPrice/amount").asLong()).isEqualTo(60_000L);
        assertThat(card.at("/discountRate").asInt()).isEqualTo(33);
        assertThat(card.at("/hasOptionSurcharge").asBoolean()).isTrue();
        assertThat(card.at("/customOrder").asBoolean()).isTrue();
        assertThat(card.at("/preorder").asBoolean()).isTrue();
        assertThat(card.at("/hoverImage/imageId").asString()).isEqualTo("9202");
        assertThat(withoutDisplayIds(previewBody)).isEqualTo(withoutDisplayIds(mainBefore));
        assertThat(displaySectionRepository.findAll()).usingRecursiveComparison().isEqualTo(sectionsBefore);
        assertThat(displayItemRepository.findAll()).usingRecursiveComparison().isEqualTo(itemsBefore);
        assertThat(body(mvc.get().uri("/api/v1/displays/main").exchange()).at("/dataBody")).isEqualTo(mainBefore);
    }

    @Test
    void legacyLookCanBeConvertedInPlaceAndDeletedLookReferenceStaysInAdmin() {
        displaySectionRepository.save(DisplaySectionEntity.builder()
            .id(880001L).sectionType(DisplaySectionType.LOOK)
            .title("기존 룩").displayOrder(7).visible(true).build());
        displayItemRepository.save(DisplayItemEntity.builder()
            .id(880002L).sectionId(880001L).displayOrder(0)
            .itemType(DisplayItemType.PRODUCT).productId(VISIBLE_PRODUCT).build());

        var legacy = exchange("GET", ADMIN_PATH + "/880001", null);
        assertThat(legacy).hasStatusOk();
        assertThat(body(legacy).at("/dataBody/items/0/product/productId").asString()).isEqualTo(String.valueOf(VISIBLE_PRODUCT));
        assertThat(body(mvc.get().uri("/api/v1/displays/main").exchange()).at("/dataBody/sections").size()).isZero();

        var created = exchange("POST", "/api/v1/admin/looks", """
            {"title":"전환 룩","visible":true,"image":{"url":"https://cdn.example.com/media/converted.jpg"},"productIds":["%d"]}
            """.formatted(VISIBLE_PRODUCT));
        assertThat(created).hasStatus(HttpStatus.CREATED);
        String lookId = body(created).at("/dataBody/lookId").asString();
        var converted = exchange("PUT", ADMIN_PATH + "/880001", """
            {"sectionType":"LOOK","title":"기존 룩","visible":true,"items":[{"itemType":"LOOK","lookId":"%s"}]}
            """.formatted(lookId));
        assertThat(converted).hasStatusOk();
        assertThat(body(converted).at("/dataBody/sectionId").asString()).isEqualTo("880001");
        assertThat(displaySectionRepository.findById(880001L).orElseThrow().getDisplayOrder()).isEqualTo(7);
        assertThat(body(mvc.get().uri("/api/v1/displays/main").exchange()).at("/dataBody/sections/0/items/0/look/lookId").asString()).isEqualTo(lookId);

        var deleted = exchange("DELETE", "/api/v1/admin/looks/" + lookId, null);
        assertThat(deleted).hasStatusOk();
        assertThat(body(exchange("GET", ADMIN_PATH + "/880001", null)).at("/dataBody/items/0/lookId").asString()).isEqualTo(lookId);
        assertThat(body(mvc.get().uri("/api/v1/displays/main").exchange()).at("/dataBody/sections/0/items").size()).isZero();
    }

    @Test
    void lookReferenceErrorsUseTheHttpErrorEnvelope() {
        for (String uri : List.of(ADMIN_PATH, "/api/v1/admin/displays/preview")) {
            for (var invalid : java.util.Map.of("0", "DISPLAY_101", "null", "DISPLAY_102", "999999", "DISPLAY_001").entrySet()) {
                String section = "{\"sectionType\":\"LOOK\",\"visible\":true,\"items\":[{\"itemType\":\"LOOK\",\"lookId\":" + invalid.getKey() + "}]}";
                String request = uri.equals(ADMIN_PATH) ? section : "{\"sections\":[" + section + "]}";
                var result = exchange("POST", uri, request);
                assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
                assertThat(body(result).at("/dataHeader/resultCode").asString()).isEqualTo(invalid.getValue());
            }
        }
        assertThat(displaySectionRepository.count()).isZero();
    }

    @Test
    void previewRejectsUnknownProductsEvenInHiddenOrExpiredDraftsWithoutWrites() {
        for (String condition : List.of("\"visible\":false", "\"visible\":true,\"endAt\":\"2000-01-01T00:00:00Z\"")) {
            var result = exchange("POST", "/api/v1/admin/displays/preview",
                "{\"sections\":[{\"sectionType\":\"PRODUCT_PICK\"," + condition + ",\"items\":[{\"itemType\":\"PRODUCT\",\"productId\":1}]}]}");
            assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
            assertThat(body(result).at("/dataHeader/resultCode").asString()).isEqualTo("PRODUCT_050");
        }
        assertThat(displaySectionRepository.count()).isZero();
        assertThat(displayItemRepository.count()).isZero();
    }

    @Test
    @DisplayName("네 고객 조회에서 USD 가격과 판매 조건을 적용하며 미지정 요청은 기준통화로 읽는다")
    void displaysAndLooksUseSelectedCurrencyWithoutFallback() {
        skuRepository.save(SkuEntity.builder().id(9_101L).productId(VISIBLE_PRODUCT).optionValueKey("1").additionalPriceAmount(1_000L)
            .additionalPriceCurrency(KRW).saleStatus(SaleStatus.ON_SALE).build());
        productPriceRepository.save(ProductPriceEntity.builder().id(9_301L).productId(VISIBLE_PRODUCT).salePriceAmount(1_200L).salePriceCurrency(USD)
            .listPriceAmount(2_500L).listPriceCurrency(USD).build());
        skuPriceRepository.save(SkuPriceEntity.builder().id(9_401L).skuId(9_101L).additionalPriceAmount(75L).additionalPriceCurrency(USD).build());
        productPriceRepository.save(ProductPriceEntity.builder().id(9_302L).productId(OTHER_PRODUCT).salePriceAmount(2_300L).salePriceCurrency(USD).build());

        String lookId = createLook(VISIBLE_PRODUCT, OTHER_PRODUCT);
        String withoutUsd = createLook(OTHER_PRODUCT);
        post("""
            {"sectionType":"PRODUCT_PICK","visible":true,"items":[
              {"itemType":"PRODUCT","productId":"%d"},{"itemType":"PRODUCT","productId":"%d"}]}
            """.formatted(VISIBLE_PRODUCT, OTHER_PRODUCT));
        post("""
            {"sectionType":"LOOK","visible":true,"items":[{"itemType":"LOOK","lookId":"%s"},{"itemType":"LOOK","lookId":"%s"}]}
            """.formatted(lookId, withoutUsd));

        Map<String, String> productPaths = Map.of(
            "/api/v1/displays/main", "/sections/1/items/0/look/products",
            "/api/v1/looks", "/contents/0/products",
            "/api/v1/looks/" + lookId, "/products",
            "/api/v1/products/" + VISIBLE_PRODUCT + "/looks", "/looks/0/products"
        );
        productPaths.forEach((uri, productsPath) -> {
            JsonNode defaultProducts = customerBody(uri).at(productsPath);
            assertThat(defaultProducts.size()).as(uri).isEqualTo(2);
            assertThat(defaultProducts.at("/0/salePrice/amount").asLong()).isEqualTo(40_000L);
            assertThat(defaultProducts.at("/0/salePrice/currency").asString()).isEqualTo("KRW");
            assertThat(defaultProducts.at("/1/productId").asString()).isEqualTo(String.valueOf(OTHER_PRODUCT));

            JsonNode selectedProducts = customerBody(uri, "USD").at(productsPath);
            assertThat(selectedProducts.size()).as(uri).isOne();
            assertThat(selectedProducts.at("/0/productId").asString()).isEqualTo(String.valueOf(VISIBLE_PRODUCT));
            assertThat(selectedProducts.at("/0/salePrice/amount").asLong()).isEqualTo(1_275L);
            assertThat(selectedProducts.at("/0/salePrice/currency").asString()).isEqualTo("USD");
            assertThat(selectedProducts.at("/0/listPrice/amount").asLong()).isEqualTo(2_500L);
        });

        JsonNode sections = customerBody("/api/v1/displays/main", "USD").at("/sections");
        assertThat(sections.at("/0/items").size()).isOne();
        assertThat(sections.at("/0/items/0/product")).isEqualTo(sections.at("/1/items/0/look/products/0"));
        assertThat(sections.at("/1/items/1/look/lookId").asString()).isEqualTo(withoutUsd);
        assertThat(sections.at("/1/items/1/look/products").size()).isZero();
        assertThat(customerBody("/api/v1/looks/" + withoutUsd, "USD").at("/products").size()).isZero();

        String unavailable = "/api/v1/products/" + OTHER_PRODUCT + "/looks";
        assertThat(customerBody(unavailable).at("/looks").size()).isEqualTo(2);
        MvcTestResult result = mvc.get().uri(unavailable).param("currency", "USD").exchange();
        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(body(result).at("/dataHeader/resultCode").asString()).isEqualTo("PRODUCT_001");
    }

    @Test
    void invalidCurrencyWinsOverMissingLookOrParentProduct() {
        for (String uri : List.of("/api/v1/displays/main", "/api/v1/looks", "/api/v1/looks/1", "/api/v1/products/1/looks")) {
            for (String[] values : List.of(new String[]{""}, new String[]{" USD"}, new String[]{"usd"}, new String[]{"KRW"}, new String[]{"USD", "KRW"})) {
                var result = mvc.get().uri(uri).param("currency", values).exchange();
                assertThat(result).as(uri).hasStatus(HttpStatus.BAD_REQUEST);
                assertThat(body(result).at("/dataHeader/resultCode").asString()).isEqualTo("PRODUCT_009");
                assertThat(result.getResponse().getHeaders(HttpHeaders.CACHE_CONTROL)).noneMatch(value -> value.contains("public"));
            }
        }
    }

    private String createLook(long... productIds) {
        var result = exchange("POST", "/api/v1/admin/looks", """
            {"title":"통합 룩","visible":true,"image":{"url":"https://cdn.example.com/media/look.jpg"},"productIds":%s}
            """.formatted(JSON.writeValueAsString(productIds)));
        assertThat(result).hasStatus(HttpStatus.CREATED);
        return body(result).at("/dataBody/lookId").asString();
    }

    private JsonNode customerBody(String uri, String... currencies) {
        var request = mvc.get().uri(uri).header(HttpHeaders.ACCEPT_LANGUAGE, "ko-KR");
        if (currencies.length > 0) {
            request.param("currency", currencies);
        }
        var result = request.exchange();
        assertThat(result).as(uri).hasStatusOk();
        assertThat(result).hasHeader(HttpHeaders.CACHE_CONTROL, "max-age=60, public");
        assertThat(result.getResponse().getHeaders(HttpHeaders.VARY)).contains("Accept-Language");
        return body(result).at("/dataBody");
    }

    private static JsonNode withoutDisplayIds(JsonNode value) {
        JsonNode copy = value.deepCopy();
        for (JsonNode section : copy.at("/sections")) {
            ((tools.jackson.databind.node.ObjectNode) section).remove("sectionId");
            for (JsonNode item : section.at("/items")) {
                ((tools.jackson.databind.node.ObjectNode) item).remove("itemId");
            }
        }
        return copy;
    }

    private MvcTestResult post(String body) {
        MvcTestResult result = exchange("POST", ADMIN_PATH, body);
        assertThat(result).hasStatus(HttpStatus.CREATED);
        return result;
    }

    private MvcTestResult exchange(String method, String uri, String body) {
        var request = mvc.method(org.springframework.http.HttpMethod.valueOf(method)).uri(uri)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.ADMIN).tokenValue());
        if (body != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return request.exchange();
    }

    private static String id(MvcTestResult result) {
        return body(result).at("/dataBody/sectionId").asString();
    }

    private static JsonNode body(MvcTestResult result) {
        return JSON.readTree(result.getResponse().getContentAsByteArray());
    }

    private static ProductEntity product(long id, boolean visible) {
        return ProductEntity.builder()
            .id(id).categoryId(10L).name("상품 " + id).saleStatus(SaleStatus.ON_SALE).visible(visible)
            .salePriceAmount(39_000L).salePriceCurrency(KRW).customOrder(false)
            .build();
    }
}
