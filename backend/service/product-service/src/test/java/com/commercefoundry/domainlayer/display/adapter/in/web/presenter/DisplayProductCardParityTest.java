package com.commercefoundry.domainlayer.display.adapter.in.web.presenter;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.commercefoundry.domainlayer.display.adapter.in.admin.presenter.DisplayPreviewAdminPresenter;
import com.commercefoundry.domainlayer.display.adapter.in.web.dto.item.DisplayElementItem;
import com.commercefoundry.domainlayer.display.application.info.DisplayMainInfo;
import com.commercefoundry.domainlayer.display.application.port.out.DisplaySectionRepositoryPort;
import com.commercefoundry.domainlayer.display.application.service.processor.DisplaySectionProcessor;
import com.commercefoundry.domainlayer.display.domain.model.DisplayItem;
import com.commercefoundry.domainlayer.display.domain.model.DisplayItemType;
import com.commercefoundry.domainlayer.display.domain.model.DisplaySection;
import com.commercefoundry.domainlayer.display.domain.model.DisplaySectionContent;
import com.commercefoundry.domainlayer.display.domain.model.DisplaySectionType;
import com.commercefoundry.domainlayer.look.domain.model.Look;
import com.commercefoundry.domainlayer.look.domain.model.LookContent;
import com.commercefoundry.domainlayer.look.domain.model.LookImage;
import com.commercefoundry.domainlayer.look.domain.model.LookItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.ProductListItemResponse;
import com.commercefoundry.domainlayer.product.adapter.in.web.presenter.ProductWebPresenter;
import com.commercefoundry.domainlayer.product.application.model.ProductSearchCriteria;
import com.commercefoundry.domainlayer.product.application.model.ProductSortType;
import com.commercefoundry.domainlayer.product.application.port.out.ProductImageRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.SkuRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.query.ProductListQueryResult;
import com.commercefoundry.domainlayer.product.application.port.out.query.SkuAggregateQueryResult;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductListProcessor;
import com.commercefoundry.domainlayer.product.domain.model.ImageType;
import com.commercefoundry.domainlayer.product.domain.model.ProductSummary;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.domainlayer.product.support.ProductFixtures;
import com.commercefoundry.global.media.MediaUrlPolicy;
import com.commercefoundry.global.properties.StoreProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.SliceImpl;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 메인 전시의 상품 카드가 상품 목록 API 의 항목과 같은 값 · 같은 JSON 모양인지 — 같은 픽스처(상품 행 · SKU 집계 · 대표 이미지)를 두 경로에 넣어 직렬화 결과를 비교한다.
 * 할인 · 옵션 추가금 · 품절 · SKU 없음 · 맞춤 제작 플래그 · 대표 이미지 유무를 섞는다.
 */
class DisplayProductCardParityTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ProductSearchCriteria CRITERIA = new ProductSearchCriteria(null, null, ProductSortType.NEWEST, 0, 20);

    @ParameterizedTest(name = "맞춤 제작 플래그 {0} · 프리오더 플래그 {1}")
    @CsvSource({"true, true", "true, false", "false, true", "false, false"})
    @DisplayName("같은 상품이면 메인 전시 product 와 상품 목록 항목의 JSON 이 같다")
    void sameCardAsProductList(boolean customOrderFeature, boolean preorderFeature) {
        List<ProductListQueryResult> rows = List.of(
            new ProductListQueryResult(1L, "할인 · 옵션 추가금", 39_000L, KRW, 45_000L, KRW, SaleStatus.ON_SALE, true, true),
            new ProductListQueryResult(2L, "품절", 20_000L, KRW, null, null, SaleStatus.ON_SALE, false, false),
            new ProductListQueryResult(3L, "SKU 없음", 10_000L, KRW, 10_000L, KRW, SaleStatus.ON_SALE, false, true),
            new ProductListQueryResult(4L, "판매 종료", 30_000L, KRW, 50_000L, KRW, SaleStatus.STOP_SELLING, true, false)
        );
        List<SkuAggregateQueryResult> aggregates = List.of(
            new SkuAggregateQueryResult(1L, true, true, 1_000L, 5_000L, 2),
            new SkuAggregateQueryResult(2L, true, false, 0L, 0L, 1),
            new SkuAggregateQueryResult(4L, true, true, 0L, 0L, 1)
        );

        ProductRepositoryPort productPort = mock(ProductRepositoryPort.class);
        SkuRepositoryPort skuPort = mock(SkuRepositoryPort.class);
        ProductImageRepositoryPort imagePort = mock(ProductImageRepositoryPort.class);
        given(productPort.searchVisible(CRITERIA)).willReturn(new SliceImpl<>(rows, PageRequest.of(0, 20), false));
        given(productPort.findVisibleListRowsByIds(anyCollection())).willReturn(rows);
        given(skuPort.aggregateByProductIds(anyCollection())).willReturn(aggregates);
        given(imagePort.findThumbnailsByProductIds(anyCollection())).willReturn(List.of(ProductFixtures.image(90L, 1L, ImageType.THUMBNAIL, 0)));
        StoreProperties storeProperties = new StoreProperties(new StoreProperties.Features(customOrderFeature, preorderFeature, false, false));
        ProductListProcessor productListProcessor = new ProductListProcessor(productPort, skuPort, imagePort, storeProperties);

        List<ProductListItemResponse> listed = new ProductWebPresenter().toListResponse(productListProcessor.search(CRITERIA)).contents();

        Map<Long, ProductSummary> summaries = productListProcessor.summarizeVisible(List.of(1L, 2L, 3L, 4L));
        DisplaySectionContent pick = new DisplaySectionContent(
            new DisplaySection(7L, DisplaySectionType.PRODUCT_PICK, null, null, null, null, null, 0, true, null, null),
            List.of(item(71L, 0, 1L), item(72L, 1, 2L), item(73L, 2, 3L), item(74L, 3, 4L))
        );
        DisplaySectionProcessor displayProcessor = new DisplaySectionProcessor(
            mock(DisplaySectionRepositoryPort.class), new SnowflakeIdGenerator(1, 1), MediaUrlPolicy.of(""), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)
        );
        DisplayMainInfo info = displayProcessor.toMainInfo(List.of(pick), summaries);
        List<DisplayElementItem> displayed = new DisplayWebPresenter().toMainResponse(info).sections().getFirst().items();

        assertThat(displayed).hasSameSizeAs(listed);
        for (int index = 0; index < listed.size(); index++) {
            JsonNode expected = JSON.valueToTree(listed.get(index));
            JsonNode actual = JSON.valueToTree(displayed.get(index).product());
            assertThat(actual).as("상품 %s", listed.get(index).productId()).isEqualTo(expected);
        }
        var look = new LookContent(
            new Look(100, "룩", null,
                new LookImage("https://cdn.example.com/look.jpg", 1200, 1600, null), true, 0),
            java.util.stream.LongStream.rangeClosed(1, 4).mapToObj(id -> new LookItem(100 + id, 100, id, (int) id - 1)).toList()
        );
        var lookSection = new DisplaySectionContent(
            new DisplaySection(8, DisplaySectionType.LOOK, null, null, null, null, null, 1, true, null, null),
            List.of(new DisplayItem(81, 8, 0, DisplayItemType.LOOK, null, null, 100L, null))
        );
        var lookInfo = displayProcessor.toMainInfo(List.of(lookSection), summaries, Map.of(100L, look));
        var lookCards = new DisplayWebPresenter().toMainResponse(lookInfo).sections().getFirst().items().getFirst().look().products();
        var previewCards = new DisplayPreviewAdminPresenter()
            .toMainResponse(lookInfo).sections().getFirst().items().getFirst().look().products();
        assertThat(JSON.<JsonNode>valueToTree(lookCards)).isEqualTo(JSON.<JsonNode>valueToTree(listed));
        assertThat(JSON.<JsonNode>valueToTree(previewCards)).isEqualTo(JSON.<JsonNode>valueToTree(listed));
        // 비교가 플래그를 실제로 탔는지 — 상품 1 은 맞춤 제작 · 프리오더가 모두 켜진 상품이라 카드 값이 스토어 플래그를 그대로 따른다
        assertThat(JSON.valueToTree(displayed.getFirst().product()).has("preorder")).isTrue();
        assertThat(displayed.getFirst().product().preorder()).isEqualTo(preorderFeature);
        assertThat(displayed.getFirst().product().customOrder()).isEqualTo(customOrderFeature);
        assertThat(displayed.get(1).product().preorder()).as("상품 설정이 꺼진 상품은 플래그와 무관하게 false").isFalse();
    }

    @org.junit.jupiter.api.Test
    @DisplayName("영어 요청이면 메인 전시 카드도 상품 목록과 같은 영문 이름 · 판매 상태이고, 섹션 유형도 영어다 — 영문 이름이 없으면 한국어 (#20)")
    void englishCardMatchesProductList() {
        java.util.Locale english = java.util.Locale.forLanguageTag("en-US");
        List<ProductListQueryResult> rows = List.of(
            new ProductListQueryResult(1L, "저고리", 39_000L, KRW, null, null, SaleStatus.ON_SALE, false, false, "Jeogori"),
            new ProductListQueryResult(2L, "치마", 20_000L, KRW, null, null, SaleStatus.STOP_SELLING, false, false, null)
        );
        ProductRepositoryPort productPort = mock(ProductRepositoryPort.class);
        SkuRepositoryPort skuPort = mock(SkuRepositoryPort.class);
        ProductImageRepositoryPort imagePort = mock(ProductImageRepositoryPort.class);
        given(productPort.searchVisible(CRITERIA)).willReturn(new SliceImpl<>(rows, PageRequest.of(0, 20), false));
        given(productPort.findVisibleListRowsByIds(anyCollection())).willReturn(rows);
        given(skuPort.aggregateByProductIds(anyCollection())).willReturn(List.of(new SkuAggregateQueryResult(1L, true, true, 0L, 0L, 1)));
        given(imagePort.findThumbnailsByProductIds(anyCollection())).willReturn(List.of());
        ProductListProcessor productListProcessor = new ProductListProcessor(productPort, skuPort, imagePort,
            new StoreProperties(new StoreProperties.Features(false, false, false, false)));

        List<ProductListItemResponse> listed = new ProductWebPresenter().toListResponse(productListProcessor.search(CRITERIA, english), english).contents();
        DisplaySectionContent pick = new DisplaySectionContent(
            new DisplaySection(7L, DisplaySectionType.PRODUCT_PICK, null, null, null, null, null, 0, true, null, null),
            List.of(item(71L, 0, 1L), item(72L, 1, 2L))
        );
        DisplaySectionProcessor displayProcessor = new DisplaySectionProcessor(
            mock(DisplaySectionRepositoryPort.class), new SnowflakeIdGenerator(1, 1), MediaUrlPolicy.of(""), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)
        );
        var section = new DisplayWebPresenter()
            .toMainResponse(displayProcessor.toMainInfo(List.of(pick), productListProcessor.summarizeVisible(List.of(1L, 2L), english)), english)
            .sections().getFirst();

        assertThat(section.sectionType().name()).isEqualTo("Product pick");
        assertThat(section.sectionType().code()).isEqualTo("PRODUCT_PICK");
        for (int index = 0; index < listed.size(); index++) {
            assertThat(JSON.<JsonNode>valueToTree(section.items().get(index).product())).isEqualTo(JSON.<JsonNode>valueToTree(listed.get(index)));
        }
        assertThat(section.items().get(0).product().name()).isEqualTo("Jeogori");
        assertThat(section.items().get(1).product().name()).as("영문 이름이 없으면 한국어").isEqualTo("치마");
        assertThat(section.items().get(1).product().saleStatus().name()).isEqualTo("No longer sold");
        // 인자 없는 경로(어드민 미리보기 등)는 한국어 그대로다
        assertThat(new DisplayWebPresenter().toMainResponse(displayProcessor.toMainInfo(List.of(pick), productListProcessor.summarizeVisible(List.of(1L, 2L))))
            .sections().getFirst().sectionType().name()).isEqualTo("상품 픽");
    }

    private static DisplayItem item(long id, int displayOrder, long productId) {
        return new DisplayItem(id, 7L, displayOrder, DisplayItemType.PRODUCT, null, productId, null);
    }
}
