package com.commercefoundry.domainlayer.product.application.service.processor;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.category.domain.model.Category;
import com.commercefoundry.domainlayer.product.application.exception.PriceSourceSnapshotReadException;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.info.CategoryPathInfo;
import com.commercefoundry.domainlayer.product.application.info.CustomOrderFieldInfo;
import com.commercefoundry.domainlayer.product.application.info.PreorderInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductContentBlockInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductDetailInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductImageInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductOptionGroupInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductOptionValueInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductSkuInfo;
import com.commercefoundry.domainlayer.product.application.port.out.PriceSourceSnapshotRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductContentBlockRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductCustomOrderFieldRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductImageRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductOptionRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.SkuRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.StockRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.query.PriceSourceSnapshotQueryResult;
import com.commercefoundry.domainlayer.product.domain.model.CustomOrderInputType;
import com.commercefoundry.domainlayer.product.domain.model.ImageType;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlock;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlockFit;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlockType;
import com.commercefoundry.domainlayer.product.domain.model.ProductCurrencyPrice;
import com.commercefoundry.domainlayer.product.domain.model.SaleAvailability;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.domainlayer.product.domain.model.SkuCurrencyPrice;
import com.commercefoundry.domainlayer.product.domain.model.Stock;
import com.commercefoundry.domainlayer.product.support.ProductFixtures;
import com.commercefoundry.global.properties.PriceSourceProperties;
import com.commercefoundry.global.properties.StoreProperties;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

@ExtendWith(MockitoExtension.class)
class ProductDetailProcessorTest {

    private static final long PRODUCT_ID = 7L;
    // 사이즈(602) 가 색상(601) 보다 먼저 보인다. 값 아이디는 색상이 작아 조합 키("5011,9001")에서는 색상이 앞이다
    private static final long COLOR = 601L;
    private static final long SIZE = 602L;
    private static final LocalDate SHIP_DATE = LocalDate.of(2026, 11, 20);
    private static final long FABRIC = 603L;
    private static final List<Category> PATH = List.of(new Category(1, null, "상의", 0, true), new Category(11, 1L, "저고리", 0, true));

    @Mock
    private ProductRepositoryPort productRepositoryPort;

    @Mock
    private ProductOptionRepositoryPort productOptionRepositoryPort;

    @Mock
    private SkuRepositoryPort skuRepositoryPort;

    @Mock
    private StockRepositoryPort stockRepositoryPort;

    @Mock
    private ProductImageRepositoryPort productImageRepositoryPort;

    @Mock
    private ProductCustomOrderFieldRepositoryPort productCustomOrderFieldRepositoryPort;

    @Mock
    private PriceSourceSnapshotRepositoryPort priceSourceSnapshotRepositoryPort;

    @Mock
    private ProductContentBlockRepositoryPort productContentBlockRepositoryPort;

    @Nested
    @DisplayName("콘텐츠 블록 (#810)")
    class ContentBlocks {

        @Test
        @DisplayName("블록이 없으면 빈 목록이고, 블록 조회는 상품 단위 한 번이다")
        void emptyWhenNoBlocks() {
            Product product = ProductFixtures.product(PRODUCT_ID);
            givenOptions();

            ProductDetailInfo detail = processor(true).getDetail(product, PATH);

            assertThat(detail.contentBlocks()).isEmpty();
            verify(productContentBlockRepositoryPort, times(1)).findAllByProductId(PRODUCT_ID);
        }

        @Test
        @DisplayName("영문 요청은 칸마다 영문을 고르고 비면 한국어로 돌아가며, 블록 이미지는 이미 읽은 갤러리 이미지로만 푼다")
        void localizesAndResolvesImagesWithoutExtraReads() {
            Product product = ProductFixtures.product(PRODUCT_ID);
            givenOptions();
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of(
                ProductFixtures.image(10, PRODUCT_ID, ImageType.THUMBNAIL, 0),
                ProductFixtures.image(11, PRODUCT_ID, ImageType.GALLERY, 1),
                ProductFixtures.image(12, PRODUCT_ID, ImageType.GALLERY, 2)
            ));
            given(productContentBlockRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of(
                new ProductContentBlock(70, PRODUCT_ID, ProductContentBlockType.CRAFT, 1, "제작 이야기", "Craft story", "<p>손바느질</p>", null, null,
                    List.of(12L, 10L, 11L)),
                new ProductContentBlock(71, PRODUCT_ID, ProductContentBlockType.FIT, 2, "착용", null, null, "<p>Relaxed</p>",
                    new ProductContentBlockFit(165, "M", "넉넉해요", null), List.of())
            ));

            ProductDetailInfo english = processor(true).getDetail(product, PATH, Locale.forLanguageTag("en-US"));
            ProductDetailInfo korean = processor(true).getDetail(product, PATH, Locale.KOREAN);

            ProductContentBlockInfo craft = english.contentBlocks().getFirst();
            assertThat(craft.type()).isEqualTo(ProductContentBlockType.CRAFT);
            assertThat(craft.title()).isEqualTo("Craft story");
            assertThat(craft.bodyHtml()).isEqualTo("<p>손바느질</p>");
            // 고른 순서대로, 대표 이미지(10)는 빠진다
            assertThat(craft.images()).extracting(ProductImageInfo::imageId).containsExactly(12L, 11L);
            ProductContentBlockInfo fit = english.contentBlocks().get(1);
            assertThat(fit.title()).isEqualTo("착용");
            assertThat(fit.bodyHtml()).isEqualTo("<p>Relaxed</p>");
            assertThat(fit.fit()).isEqualTo(new ProductContentBlockInfo.Fit(165, "M", "넉넉해요"));
            assertThat(korean.contentBlocks().getFirst().title()).isEqualTo("제작 이야기");
            assertThat(korean.contentBlocks().get(1).bodyHtml()).isNull();
            // 블록 이미지를 풀려고 미디어를 다시 읽지 않는다 — 상세 두 번에 두 번이다
            verify(productImageRepositoryPort, times(2)).findAllByProductId(PRODUCT_ID);
        }
    }

    @Nested
    @DisplayName("getVisibleProduct")
    class GetVisibleProduct {

        @Test
        @DisplayName("없거나 숨긴 상품(포트가 비워 준다)이면 PRODUCT_001 이다")
        void notFound() {
            given(productRepositoryPort.findVisibleById(PRODUCT_ID)).willReturn(Optional.empty());

            assertThatThrownBy(() -> processor(true).getVisibleProduct(PRODUCT_ID))
                .isInstanceOf(ProductException.class)
                .extracting(exception -> ((ProductException) exception).getErrorCode())
                .isEqualTo(ProductErrorCode.NOT_FOUND_PRODUCT);
        }

        @Test
        @DisplayName("판매 종료 상품도 돌려준다")
        void stopSellingIsVisible() {
            Product product = ProductFixtures.product(PRODUCT_ID, SaleStatus.STOP_SELLING, true, false);
            given(productRepositoryPort.findVisibleById(PRODUCT_ID)).willReturn(Optional.of(product));

            assertThat(processor(true).getVisibleProduct(PRODUCT_ID)).isEqualTo(product);
        }
    }

    @Nested
    @DisplayName("getDetail")
    class GetDetail {

        @Test
        @DisplayName("옵션 그룹 · 값 · SKU · 이미지를 상품 단위로 읽어 화면 순서로 조립한다")
        void assemblesDetail() {
            Product product = ProductFixtures.product(PRODUCT_ID);
            givenOptions();
            given(skuRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of(
                ProductFixtures.sku(1, PRODUCT_ID, "5011,9001", 0, SaleStatus.ON_SALE),
                ProductFixtures.sku(2, PRODUCT_ID, "5012,9002", 5_000, SaleStatus.ON_SALE),
                ProductFixtures.sku(3, PRODUCT_ID, "5011,9002", 3_000, SaleStatus.STOP_SELLING)
            ));
            given(stockRepositoryPort.findAllBySkuIds(List.of(1L, 2L, 3L))).willReturn(ProductFixtures.stocks(1, 2, 3));
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of(
                ProductFixtures.image(10, PRODUCT_ID, ImageType.THUMBNAIL, 0),
                ProductFixtures.image(11, PRODUCT_ID, ImageType.GALLERY, 1),
                ProductFixtures.image(12, PRODUCT_ID, ImageType.GALLERY, 2)
            ));

            ProductDetailInfo detail = processor(true).getDetail(product, PATH);

            assertThat(detail.categoryPath()).containsExactly(new CategoryPathInfo(1, "상의"), new CategoryPathInfo(11, "저고리"));
            assertThat(detail.thumbnail().imageId()).isEqualTo(10L);
            assertThat(detail.images()).extracting(ProductImageInfo::imageId).containsExactly(11L, 12L);

            assertThat(detail.optionGroups()).extracting(ProductOptionGroupInfo::optionGroupId).containsExactly(SIZE, COLOR);
            assertThat(detail.optionGroups().get(0).values()).extracting(ProductOptionValueInfo::optionValueId).containsExactly(9001L, 9002L);
            assertThat(detail.optionGroups().get(1).values()).extracting(ProductOptionValueInfo::optionValueId).containsExactly(5011L, 5012L);

            assertThat(detail.skus()).extracting(ProductSkuInfo::skuId).containsExactly(1L, 2L, 3L);
            assertThat(detail.skus()).extracting(ProductSkuInfo::optionValueIds)
                .as("조합 키의 오름차순이 아니라 옵션 그룹 순(사이즈 → 색상)이다")
                .containsExactly(List.of(9001L, 5011L), List.of(9002L, 5012L), List.of(9002L, 5011L));
            assertThat(detail.skus().get(1).salePrice()).isEqualTo(Money.of(44_000, KRW));
            assertThat(detail.skus().get(1).additionalPrice()).isEqualTo(Money.of(5_000, KRW));
            assertThat(detail.skus().get(2).saleStatus()).isEqualTo(SaleAvailability.STOP_SELLING);

            assertThat(detail.salePrice()).as("판매중 SKU 최소 추가금 0").isEqualTo(Money.of(ProductFixtures.BASE_PRICE, KRW));
            assertThat(detail.saleStatus()).isEqualTo(SaleAvailability.ON_SALE);
            assertThat(detail.discountRate()).isEqualTo(13);
            assertThat(detail.maxQuantityPerOrder()).isEqualTo(10);
            assertThat(detail.customOrder()).isNull();
            verifyNoInteractions(productCustomOrderFieldRepositoryPort);
            verifyNoInteractions(priceSourceSnapshotRepositoryPort);
        }

        @Test
        @DisplayName("대표 이미지가 여럿이면(데이터 오류) 노출 순서 → 아이디 순으로 읽은 첫 것을 쓰고, 갤러리에는 섞지 않는다")
        void firstThumbnailWins() {
            givenNoOptionsOrSkus();
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of(
                ProductFixtures.image(30, PRODUCT_ID, ImageType.THUMBNAIL, 0),
                ProductFixtures.image(40, PRODUCT_ID, ImageType.THUMBNAIL, 0),
                ProductFixtures.image(11, PRODUCT_ID, ImageType.GALLERY, 1)
            ));

            ProductDetailInfo detail = processor(true).getDetail(ProductFixtures.product(PRODUCT_ID), PATH);

            assertThat(detail.thumbnail().imageId()).isEqualTo(30L);
            assertThat(detail.images()).extracting(ProductImageInfo::imageId).containsExactly(11L);
        }

        @Test
        @DisplayName("판매 종료 상품도 상세를 조립한다 — 상품 · SKU 모두 판매 종료다")
        void stopSellingProduct() {
            givenOptions();
            given(skuRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of(
                ProductFixtures.sku(1, PRODUCT_ID, "5011,9001", 0, SaleStatus.ON_SALE),
                ProductFixtures.sku(2, PRODUCT_ID, "5012,9002", 5_000, SaleStatus.ON_SALE)
            ));
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of());

            ProductDetailInfo detail = processor(true).getDetail(ProductFixtures.product(PRODUCT_ID, SaleStatus.STOP_SELLING, true, false), PATH);

            assertThat(detail.saleStatus()).isEqualTo(SaleAvailability.STOP_SELLING);
            assertThat(detail.skus()).extracting(ProductSkuInfo::saleStatus).containsOnly(SaleAvailability.STOP_SELLING);
            assertThat(detail.skus()).hasSize(2);
            assertThat(detail.salePrice()).isEqualTo(Money.of(ProductFixtures.BASE_PRICE, KRW));
        }

        @Test
        @DisplayName("재고: SKU 아이디로 한 번에 읽고, 수량 0 · 재고 행 없음은 품절, 무제한은 판매중이다. 판매중 SKU 가 모두 품절이면 상품도 품절이다")
        void stockDecidesSoldOut() {
            givenOptions();
            given(skuRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of(
                ProductFixtures.sku(1, PRODUCT_ID, "5011,9001", 0, SaleStatus.ON_SALE),
                ProductFixtures.sku(2, PRODUCT_ID, "5012,9002", 5_000, SaleStatus.ON_SALE),
                ProductFixtures.sku(3, PRODUCT_ID, "5011,9002", 3_000, SaleStatus.STOP_SELLING)
            ));
            // 1 은 수량 0, 2 는 재고 행이 없다, 3 은 재고가 있지만 판매 종료다
            given(stockRepositoryPort.findAllBySkuIds(List.of(1L, 2L, 3L))).willReturn(List.of(new Stock(1, true, 0), ProductFixtures.stock(3)));
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of());

            ProductDetailInfo detail = processor(true).getDetail(ProductFixtures.product(PRODUCT_ID), PATH);

            assertThat(detail.skus()).extracting(ProductSkuInfo::saleStatus)
                .containsExactly(SaleAvailability.SOLD_OUT, SaleAvailability.SOLD_OUT, SaleAvailability.STOP_SELLING);
            assertThat(detail.saleStatus()).isEqualTo(SaleAvailability.SOLD_OUT);
            assertThat(detail.salePrice()).as("품절이어도 판매중 SKU 최소 추가금으로 계산한다").isEqualTo(Money.of(ProductFixtures.BASE_PRICE, KRW));
            verify(stockRepositoryPort, times(1)).findAllBySkuIds(anyCollection());
        }

        @Test
        @DisplayName("재고: 무제한 SKU 는 수량과 무관하게 판매중이다")
        void unlimitedStockIsOnSale() {
            given(productOptionRepositoryPort.findGroupsByProductId(PRODUCT_ID)).willReturn(List.of());
            given(productOptionRepositoryPort.findValuesByProductId(PRODUCT_ID)).willReturn(List.of());
            given(skuRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of(ProductFixtures.sku(1, PRODUCT_ID, "", 0, SaleStatus.ON_SALE)));
            given(stockRepositoryPort.findAllBySkuIds(List.of(1L))).willReturn(List.of(new Stock(1, false, 0)));
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of());

            ProductDetailInfo detail = processor(true).getDetail(ProductFixtures.product(PRODUCT_ID), PATH);

            assertThat(detail.skus()).extracting(ProductSkuInfo::saleStatus).containsExactly(SaleAvailability.ON_SALE);
            assertThat(detail.saleStatus()).isEqualTo(SaleAvailability.ON_SALE);
        }

        @Test
        @DisplayName("상품의 옵션 값 목록에 없는 값 아이디는 그룹 순으로 정렬한 값 뒤에 키 순서대로 붙인다")
        void unknownOptionValueGoesLast() {
            givenOptions();
            given(skuRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of(ProductFixtures.sku(1, PRODUCT_ID, "7000,7001,9001", 0, SaleStatus.ON_SALE)));
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of());

            ProductDetailInfo detail = processor(true).getDetail(ProductFixtures.product(PRODUCT_ID), PATH);

            assertThat(detail.skus().getFirst().optionValueIds()).containsExactly(9001L, 7000L, 7001L);
        }

        @Test
        @DisplayName("은퇴: 은퇴 그룹 · 값과 은퇴 값(은퇴 그룹의 값 포함)을 쓰는 SKU 는 빠지고, 살아 있는 값만 쓰는 판매 종료 SKU 는 남는다 — 재고 · 요약도 남은 SKU 로만 본다")
        void excludesRetiredOptionsAndSkus() {
            // 소재(603) 그룹은 은퇴했고 그 값 7001 은 값 자신은 은퇴하지 않았다. 색상 값 5012 는 값만 은퇴했다
            given(productOptionRepositoryPort.findGroupsByProductId(PRODUCT_ID)).willReturn(List.of(
                ProductFixtures.group(SIZE, PRODUCT_ID, "사이즈", 1),
                ProductFixtures.group(COLOR, PRODUCT_ID, "색상", 2),
                ProductFixtures.retiredGroup(FABRIC, PRODUCT_ID, "소재", 3)
            ));
            given(productOptionRepositoryPort.findValuesByProductId(PRODUCT_ID)).willReturn(List.of(
                ProductFixtures.value(5011, COLOR, PRODUCT_ID, "쪽빛", 1),
                ProductFixtures.value(7001, FABRIC, PRODUCT_ID, "면", 1),
                ProductFixtures.value(9001, SIZE, PRODUCT_ID, "M", 1),
                ProductFixtures.retiredValue(5012, COLOR, PRODUCT_ID, "아이보리", 2),
                ProductFixtures.value(9002, SIZE, PRODUCT_ID, "L", 2)
            ));
            // 판매중 최저 추가금(0)은 은퇴 값을 쓰는 2 · 4 에만 있다 — 요약이 거르기 전 목록으로 계산하면 기본 판매가가 나온다
            given(skuRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of(
                ProductFixtures.sku(1, PRODUCT_ID, "5011,9001", 5_000, SaleStatus.ON_SALE),
                ProductFixtures.sku(2, PRODUCT_ID, "5012,9002", 0, SaleStatus.ON_SALE),
                ProductFixtures.sku(3, PRODUCT_ID, "5011,9002", 3_000, SaleStatus.STOP_SELLING),
                ProductFixtures.sku(4, PRODUCT_ID, "5011,7001,9001", 0, SaleStatus.ON_SALE)
            ));
            given(stockRepositoryPort.findAllBySkuIds(List.of(1L, 3L))).willReturn(ProductFixtures.stocks(1, 3));
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of());

            ProductDetailInfo detail = processor(true).getDetail(ProductFixtures.product(PRODUCT_ID), PATH);

            assertThat(detail.optionGroups()).extracting(ProductOptionGroupInfo::optionGroupId).containsExactly(SIZE, COLOR);
            assertThat(detail.optionGroups().get(0).values()).extracting(ProductOptionValueInfo::optionValueId).containsExactly(9001L, 9002L);
            assertThat(detail.optionGroups().get(1).values()).extracting(ProductOptionValueInfo::optionValueId).containsExactly(5011L);
            assertThat(detail.skus()).extracting(ProductSkuInfo::skuId).containsExactly(1L, 3L);
            assertThat(detail.skus()).extracting(ProductSkuInfo::saleStatus).containsExactly(SaleAvailability.ON_SALE, SaleAvailability.STOP_SELLING);
            assertThat(detail.salePrice()).as("남은 판매중 SKU(1)의 추가금 5,000 기준").isEqualTo(Money.of(ProductFixtures.BASE_PRICE + 5_000, KRW));
            assertThat(detail.saleStatus()).isEqualTo(SaleAvailability.ON_SALE);
            verify(stockRepositoryPort).findAllBySkuIds(List.of(1L, 3L));
        }

        @Test
        @DisplayName("은퇴: 판매중 SKU 가 모두 은퇴 값을 쓰면 남은 SKU 에 판매중이 없어 상품은 판매 종료다")
        void allOnSaleSkusRetired() {
            givenOptionsWithRetiredValue();
            given(skuRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of(
                ProductFixtures.sku(1, PRODUCT_ID, "5012,9001", 0, SaleStatus.ON_SALE),
                ProductFixtures.sku(2, PRODUCT_ID, "5011,9001", 0, SaleStatus.STOP_SELLING)
            ));
            given(stockRepositoryPort.findAllBySkuIds(List.of(2L))).willReturn(ProductFixtures.stocks(2));
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of());

            ProductDetailInfo detail = processor(true).getDetail(ProductFixtures.product(PRODUCT_ID), PATH);

            assertThat(detail.skus()).extracting(ProductSkuInfo::skuId).containsExactly(2L);
            assertThat(detail.saleStatus()).isEqualTo(SaleAvailability.STOP_SELLING);
        }

        @Test
        @DisplayName("SKU 가 0건이면 skus 는 비고 판매 종료 · 기본 판매가다. 이미지가 없으면 대표 이미지는 null 이다")
        void noSku() {
            given(productOptionRepositoryPort.findGroupsByProductId(PRODUCT_ID)).willReturn(List.of());
            given(productOptionRepositoryPort.findValuesByProductId(PRODUCT_ID)).willReturn(List.of());
            given(skuRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of());
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of());

            ProductDetailInfo detail = processor(true).getDetail(ProductFixtures.product(PRODUCT_ID), List.of());

            assertThat(detail.skus()).isEmpty();
            assertThat(detail.optionGroups()).isEmpty();
            assertThat(detail.saleStatus()).isEqualTo(SaleAvailability.STOP_SELLING);
            assertThat(detail.salePrice()).isEqualTo(Money.of(ProductFixtures.BASE_PRICE, KRW));
            assertThat(detail.thumbnail()).isNull();
            assertThat(detail.images()).isEmpty();
            assertThat(detail.categoryPath()).isEmpty();
        }

        @Test
        @DisplayName("옵션이 없는 상품은 optionGroups 가 비고 optionValueIds 가 빈 SKU 하나다")
        void productWithoutOptions() {
            given(productOptionRepositoryPort.findGroupsByProductId(PRODUCT_ID)).willReturn(List.of());
            given(productOptionRepositoryPort.findValuesByProductId(PRODUCT_ID)).willReturn(List.of());
            given(skuRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of(ProductFixtures.sku(1, PRODUCT_ID, "", 0, SaleStatus.ON_SALE)));
            given(stockRepositoryPort.findAllBySkuIds(List.of(1L))).willReturn(ProductFixtures.stocks(1));
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of());

            ProductDetailInfo detail = processor(true).getDetail(ProductFixtures.product(PRODUCT_ID), PATH);

            assertThat(detail.optionGroups()).isEmpty();
            assertThat(detail.skus()).singleElement().satisfies(sku -> assertThat(sku.optionValueIds()).isEmpty());
            assertThat(detail.saleStatus()).isEqualTo(SaleAvailability.ON_SALE);
        }

        @Test
        @DisplayName("스토어 플래그와 상품 설정이 모두 켜지면 맞춤 제작 입력 항목을 읽어 안내를 만든다")
        void customOrderLoadsFields() {
            givenNoOptionsSkusOrImages();
            given(productCustomOrderFieldRepositoryPort.findAllByProductId(PRODUCT_ID))
                .willReturn(List.of(ProductFixtures.numberField(1, PRODUCT_ID, "chest", 0)));

            ProductDetailInfo detail = processor(true).getDetail(ProductFixtures.product(PRODUCT_ID, SaleStatus.ON_SALE, true, true), PATH);

            assertThat(detail.customOrder().notice()).isEqualTo("제작 착수 후 취소 불가");
            assertThat(detail.customOrder().leadTimeDays()).isEqualTo(14);
            assertThat(detail.customOrder().fields()).containsExactly(CustomOrderFieldInfo.builder()
                .fieldKey("chest").label("가슴둘레").inputType(CustomOrderInputType.NUMBER).unit("cm").required(true)
                .min(new BigDecimal("60")).max(new BigDecimal("150")).step(new BigDecimal("0.5")).helpText("겨드랑이 아래")
                .build());
        }

        @Test
        @DisplayName("스토어 플래그가 꺼지면 맞춤 제작 상품이어도 입력 항목을 읽지 않고 null 이다")
        void customOrderFlagOff() {
            givenNoOptionsSkusOrImages();

            ProductDetailInfo detail = processor(false).getDetail(ProductFixtures.product(PRODUCT_ID, SaleStatus.ON_SALE, true, true), PATH);

            assertThat(detail.customOrder()).isNull();
            verifyNoInteractions(productCustomOrderFieldRepositoryPort);
        }

        @Test
        @DisplayName("맞춤 제작 상품이 아니면 플래그가 켜져 있어도 입력 항목을 읽지 않고 null 이다")
        void notCustomOrderProduct() {
            givenNoOptionsSkusOrImages();

            ProductDetailInfo detail = processor(true).getDetail(ProductFixtures.product(PRODUCT_ID), PATH);

            assertThat(detail.customOrder()).isNull();
            verifyNoInteractions(productCustomOrderFieldRepositoryPort);
        }
    }

    @Nested
    @DisplayName("getDetail — 프리오더")
    class Preorder {

        @Test
        @DisplayName("스토어 플래그와 상품 설정이 모두 켜지면 발송 예정일을 담은 안내를 만든다 — 판매 상태는 일반 상품처럼 재고로 정한다")
        void preorderWithShipDate() {
            given(productOptionRepositoryPort.findGroupsByProductId(PRODUCT_ID)).willReturn(List.of());
            given(productOptionRepositoryPort.findValuesByProductId(PRODUCT_ID)).willReturn(List.of());
            given(skuRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of(ProductFixtures.sku(1, PRODUCT_ID, "", 0, SaleStatus.ON_SALE)));
            given(stockRepositoryPort.findAllBySkuIds(List.of(1L))).willReturn(List.of(new Stock(1, true, 0)));
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of());

            ProductDetailInfo detail = processor(features(false, true, false)).getDetail(ProductFixtures.preorderProduct(PRODUCT_ID, SHIP_DATE), PATH);

            assertThat(detail.preorder()).isEqualTo(new PreorderInfo(SHIP_DATE));
            assertThat(detail.saleStatus()).as("프리오더여도 재고가 없으면 품절이다").isEqualTo(SaleAvailability.SOLD_OUT);
            assertThat(detail.customOrder()).isNull();
        }

        @Test
        @DisplayName("발송 예정일이 없는 프리오더 상품은 날짜만 null 인 안내다 — '발송일 추후 안내'")
        void preorderWithoutShipDate() {
            givenNoOptionsSkusOrImages();

            ProductDetailInfo detail = processor(features(false, true, false)).getDetail(ProductFixtures.preorderProduct(PRODUCT_ID, null), PATH);

            assertThat(detail.preorder()).isNotNull();
            assertThat(detail.preorder().expectedShipDate()).isNull();
        }

        @Test
        @DisplayName("스토어 플래그가 꺼지면 프리오더 상품이어도 null 이다")
        void preorderFlagOff() {
            givenNoOptionsSkusOrImages();

            ProductDetailInfo detail = processor(features(true, false, true)).getDetail(ProductFixtures.preorderProduct(PRODUCT_ID, SHIP_DATE), PATH);

            assertThat(detail.preorder()).isNull();
        }

        @Test
        @DisplayName("프리오더 상품이 아니면 플래그가 켜져 있어도 null 이다")
        void notPreorderProduct() {
            givenNoOptionsSkusOrImages();

            ProductDetailInfo detail = processor(features(false, true, false)).getDetail(ProductFixtures.product(PRODUCT_ID), PATH);

            assertThat(detail.preorder()).isNull();
        }
    }

    @Nested
    @DisplayName("getDetail — 갤러리 영상")
    class GalleryVideo {

        /** 포트 계약대로 유형을 가리지 않고 노출 순서 → 아이디 오름차순이다. 이미지 12 와 영상 21 은 순서가 같다(유니크 키가 유형별이라 가능). */
        private void givenMixedMedia() {
            givenNoOptionsOrSkus();
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of(
                ProductFixtures.image(10, PRODUCT_ID, ImageType.THUMBNAIL, 0),
                ProductFixtures.video(20, PRODUCT_ID, 0),
                ProductFixtures.image(11, PRODUCT_ID, ImageType.GALLERY, 1),
                ProductFixtures.image(12, PRODUCT_ID, ImageType.GALLERY, 2),
                ProductFixtures.video(21, PRODUCT_ID, 2),
                ProductFixtures.image(13, PRODUCT_ID, ImageType.GALLERY, 3)
            ));
        }

        @Test
        @DisplayName("플래그가 켜지면 영상을 이미지와 노출 순서 → 아이디 순으로 섞고 포스터를 담는다. 대표 이미지는 THUMBNAIL 만이다")
        void videoFlagOn() {
            givenMixedMedia();

            ProductDetailInfo detail = processor(features(false, false, true)).getDetail(ProductFixtures.product(PRODUCT_ID), PATH);

            assertThat(detail.images()).extracting(ProductImageInfo::imageId).containsExactly(20L, 11L, 12L, 21L, 13L);
            assertThat(detail.images()).extracting(ProductImageInfo::imageType)
                .containsExactly(ImageType.VIDEO, ImageType.GALLERY, ImageType.GALLERY, ImageType.VIDEO, ImageType.GALLERY);
            assertThat(detail.images().getFirst().posterUrl()).isEqualTo("https://cdn.example.com/20-poster.jpg");
            assertThat(detail.images().get(1).posterUrl()).isNull();
            assertThat(detail.thumbnail().imageId()).isEqualTo(10L);
        }

        @Test
        @DisplayName("플래그가 꺼지면 영상을 뺀다 — 이미지 순서는 그대로다")
        void videoFlagOff() {
            givenMixedMedia();

            ProductDetailInfo detail = processor(features(true, true, false)).getDetail(ProductFixtures.product(PRODUCT_ID), PATH);

            assertThat(detail.images()).extracting(ProductImageInfo::imageId).containsExactly(11L, 12L, 13L);
            assertThat(detail.images()).extracting(ProductImageInfo::imageType).containsOnly(ImageType.GALLERY);
        }

        @Test
        @DisplayName("대표 이미지가 없으면 순서 0 의 영상이 있어도 대표 이미지는 null 이다 — 영상 · 갤러리 이미지로 대신하지 않는다")
        void videoNeverBecomesThumbnail() {
            givenNoOptionsOrSkus();
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of(
                ProductFixtures.video(20, PRODUCT_ID, 0),
                ProductFixtures.image(11, PRODUCT_ID, ImageType.GALLERY, 0)
            ));

            ProductDetailInfo detail = processor(features(false, false, true)).getDetail(ProductFixtures.product(PRODUCT_ID), PATH);

            assertThat(detail.thumbnail()).isNull();
            assertThat(detail.images()).extracting(ProductImageInfo::imageId).containsExactly(20L, 11L);
        }
    }

    /**
     * PRICE_BOOK(#20 B4). 상세가 받은 상품 · 읽은 SKU 의 가격을 일부러 원천과 다르게 두어, 응답이 snapshot 투영(가격행) 값을 쓰는지 본다.
     * 실제 경로에서는 같은 TX 의 한 시점이라 두 값이 같다.
     */
    @Nested
    @DisplayName("getDetail — PRICE_BOOK")
    class PriceBook {

        private static final String FAILURE_MESSAGE = "상품 상세 가격 원천을 사용할 수 없습니다";

        @Test
        @DisplayName("호출자 TX 에 참여한 snapshot 의 투영으로 판매가 · 정가 · SKU 추가금 · SKU 판매가를 계산한다 — 은퇴로 걸러진 SKU 는 투영에만 있어도 된다")
        void usesProjectedPrices() {
            givenPriceBookOptionsAndSkus();
            given(priceSourceSnapshotRepositoryPort.readByProductIdsInCurrentTransaction(List.of(PRODUCT_ID))).willReturn(snapshot(
                List.of(productPrice(39_000)), List.of(skuPrice(201, 1, 0), skuPrice(202, 2, 5_000), skuPrice(203, 3, 3_000))));
            given(stockRepositoryPort.findAllBySkuIds(List.of(1L, 2L))).willReturn(ProductFixtures.stocks(1, 2));
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of());

            ProductDetailInfo detail = priceBookProcessor().getDetail(staleProduct(), PATH);

            assertThat(detail.salePrice()).isEqualTo(Money.of(ProductFixtures.BASE_PRICE, KRW));
            assertThat(detail.listPrice()).isEqualTo(Money.of(ProductFixtures.LIST_PRICE, KRW));
            assertThat(detail.discountRate()).isEqualTo(13);
            assertThat(detail.saleStatus()).isEqualTo(SaleAvailability.ON_SALE);
            assertThat(detail.skus()).extracting(ProductSkuInfo::skuId).containsExactly(1L, 2L);
            assertThat(detail.skus()).extracting(ProductSkuInfo::additionalPrice).containsExactly(Money.zero(KRW), Money.of(5_000, KRW));
            assertThat(detail.skus()).extracting(ProductSkuInfo::salePrice).containsExactly(Money.of(39_000, KRW), Money.of(44_000, KRW));
            assertThat(detail.name()).as("비가격 필드는 상세가 받은 상품 그대로").isEqualTo("상품" + PRODUCT_ID);
        }

        @Test
        @DisplayName("legacy 와 가격행이 어긋나면(drift) 고정 내부 오류다")
        void drift() {
            givenPriceBookOptionsAndSkus();
            given(priceSourceSnapshotRepositoryPort.readByProductIdsInCurrentTransaction(List.of(PRODUCT_ID))).willReturn(snapshot(
                List.of(productPrice(39_001)), List.of(skuPrice(201, 1, 0), skuPrice(202, 2, 5_000), skuPrice(203, 3, 3_000))));

            assertSanitizedFailure("LEGACY_DRIFT");
        }

        @Test
        @DisplayName("가격행이 빠지면 보완하지 않고 고정 내부 오류다")
        void missingPriceRow() {
            givenPriceBookOptionsAndSkus();
            given(priceSourceSnapshotRepositoryPort.readByProductIdsInCurrentTransaction(List.of(PRODUCT_ID))).willReturn(snapshot(
                List.of(productPrice(39_000)), List.of(skuPrice(201, 1, 0), skuPrice(203, 3, 3_000))));

            assertSanitizedFailure("INVALID_PRICE_BOOK");
        }

        @Test
        @DisplayName("snapshot 읽기가 실패하면 고정 내부 오류다")
        void snapshotReadFailure() {
            givenPriceBookOptionsAndSkus();
            given(priceSourceSnapshotRepositoryPort.readByProductIdsInCurrentTransaction(List.of(PRODUCT_ID)))
                .willThrow(new PriceSourceSnapshotReadException(PriceSourceSnapshotReadException.Reason.CALLER_TRANSACTION_REQUIRED));

            assertSanitizedFailure("CALLER_TRANSACTION_REQUIRED");
        }

        @Test
        @DisplayName("상세가 읽은 SKU 가 투영에 없으면 고정 내부 오류다")
        void skuNotInProjection() {
            givenPriceBookOptionsAndSkus();
            given(priceSourceSnapshotRepositoryPort.readByProductIdsInCurrentTransaction(List.of(PRODUCT_ID))).willReturn(
                new PriceSourceSnapshotQueryResult(List.of(PRODUCT_ID), List.of(ProductFixtures.product(PRODUCT_ID)),
                    List.of(ProductFixtures.sku(1, PRODUCT_ID, "5011,9001", 0, SaleStatus.ON_SALE)),
                    List.of(productPrice(39_000)), List.of(skuPrice(201, 1, 0))));

            assertSanitizedFailure("SKU_NOT_IN_PROJECTION");
        }

        /** 예외는 메시지 고정 · cause 없음, 로그는 사유 이름만 담은 warn 한 줄. 상품 · SKU 아이디와 금액은 어디에도 없다. 재고 · 이미지는 읽지 않는다. */
        private void assertSanitizedFailure(String reason) {
            Logger logger = (Logger) LoggerFactory.getLogger(ProductDetailProcessor.class);
            ListAppender<ILoggingEvent> events = new ListAppender<>();
            events.start();
            logger.addAppender(events);
            try {
                Throwable error = catchThrowable(() -> priceBookProcessor().getDetail(staleProduct(), PATH));

                assertThat(error).isExactlyInstanceOf(IllegalStateException.class).hasMessage(FAILURE_MESSAGE).hasNoCause();
                assertThat(error.getSuppressed()).isEmpty();
                assertThat(events.list).singleElement().satisfies(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.WARN);
                    assertThat(event.getFormattedMessage()).isEqualTo("price source unavailable for product detail. reason=" + reason);
                    assertThat(event.getThrowableProxy()).isNull();
                });
                verifyNoInteractions(stockRepositoryPort, productImageRepositoryPort, productCustomOrderFieldRepositoryPort);
            } finally {
                logger.detachAppender(events);
                events.stop();
            }
        }

        /** 색상 쪽빛(5011) · 은퇴 아이보리(5012), 사이즈 M(9001) · L(9002). SKU 3 은 은퇴 값을 써서 상세에서 빠진다. SKU 2 추가금(9)은 원천(5,000)과 다르다. */
        private void givenPriceBookOptionsAndSkus() {
            given(productOptionRepositoryPort.findGroupsByProductId(PRODUCT_ID)).willReturn(List.of(
                ProductFixtures.group(SIZE, PRODUCT_ID, "사이즈", 1),
                ProductFixtures.group(COLOR, PRODUCT_ID, "색상", 2)
            ));
            given(productOptionRepositoryPort.findValuesByProductId(PRODUCT_ID)).willReturn(List.of(
                ProductFixtures.value(5011, COLOR, PRODUCT_ID, "쪽빛", 1),
                ProductFixtures.value(9001, SIZE, PRODUCT_ID, "M", 1),
                ProductFixtures.retiredValue(5012, COLOR, PRODUCT_ID, "아이보리", 2),
                ProductFixtures.value(9002, SIZE, PRODUCT_ID, "L", 2)
            ));
            given(skuRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of(
                ProductFixtures.sku(1, PRODUCT_ID, "5011,9001", 0, SaleStatus.ON_SALE),
                ProductFixtures.sku(2, PRODUCT_ID, "5011,9002", 9, SaleStatus.ON_SALE),
                ProductFixtures.sku(3, PRODUCT_ID, "5012,9001", 3_000, SaleStatus.STOP_SELLING)
            ));
        }

        /** 원천의 legacy 상품 · 전체 SKU(은퇴 SKU 3 포함)와 주어진 기준통화 가격행. */
        private PriceSourceSnapshotQueryResult snapshot(List<ProductCurrencyPrice> productPrices, List<SkuCurrencyPrice> skuPrices) {
            return new PriceSourceSnapshotQueryResult(List.of(PRODUCT_ID), List.of(ProductFixtures.product(PRODUCT_ID)), List.of(
                ProductFixtures.sku(1, PRODUCT_ID, "5011,9001", 0, SaleStatus.ON_SALE),
                ProductFixtures.sku(2, PRODUCT_ID, "5011,9002", 5_000, SaleStatus.ON_SALE),
                ProductFixtures.sku(3, PRODUCT_ID, "5012,9001", 3_000, SaleStatus.STOP_SELLING)
            ), productPrices, skuPrices);
        }

        /** 상세가 받은 상품 — 가격만 원천과 다르다. */
        private Product staleProduct() {
            return ProductFixtures.product(PRODUCT_ID).withPricing(Money.of(1, KRW), null);
        }

        private ProductCurrencyPrice productPrice(long saleAmount) {
            return new ProductCurrencyPrice(101, PRODUCT_ID, Money.of(saleAmount, KRW), Money.of(ProductFixtures.LIST_PRICE, KRW));
        }

        private SkuCurrencyPrice skuPrice(long id, long skuId, long amount) {
            return new SkuCurrencyPrice(id, skuId, Money.of(amount, KRW));
        }

        private ProductDetailProcessor priceBookProcessor() {
            return processor(features(true, false, false), PriceSourceProperties.Mode.PRICE_BOOK);
        }
    }

    /**
     * 명시 통화(#20 C1). 상품 7 은 KRW 기준(39,000 · 정가 45,000)이고, SKU 1(추가금 0) · 2(5,000) 는 판매중, SKU 3 은 은퇴 값을 써서 상세에서 빠진다.
     * USD 가격행은 상품 3,000(정가 3,500)과 SKU 1(0)만 있어 SKU 2 는 USD 로 팔지 않는다.
     */
    @Nested
    @DisplayName("getDetail — 명시 통화 (#20 C1)")
    class ExplicitCurrency {

        private static final CurrencyCode USD = CurrencyCode.USD;

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.EnumSource(PriceSourceProperties.Mode.class)
        @DisplayName("기준통화와 다른 통화 — 모드와 상관없이 snapshot 한 번으로 그 통화 상단 가격 · SKU 가격을 내고, 팔지 않는 SKU 만 가격 null · soldInCurrency=false 다")
        void usesCurrencyRows(PriceSourceProperties.Mode mode) {
            givenSkus();
            given(priceSourceSnapshotRepositoryPort.readByProductIdsInCurrentTransaction(List.of(PRODUCT_ID)))
                .willReturn(snapshot(List.of(usdProductPrice()), List.of(skuPrice(211, 1, USD, 0))));
            given(stockRepositoryPort.findAllBySkuIds(List.of(1L, 2L))).willReturn(ProductFixtures.stocks(1, 2));
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of());

            ProductDetailInfo detail = currencyProcessor(mode).getDetail(ProductFixtures.product(PRODUCT_ID), PATH, Locale.KOREAN, USD);

            assertThat(detail.salePrice()).isEqualTo(Money.of(3_000, USD));
            assertThat(detail.listPrice()).isEqualTo(Money.of(3_500, USD));
            assertThat(detail.discountRate()).isEqualTo(14);
            assertThat(detail.saleStatus()).isEqualTo(SaleAvailability.ON_SALE);
            assertThat(detail.skus()).extracting(ProductSkuInfo::skuId, ProductSkuInfo::additionalPrice, ProductSkuInfo::salePrice,
                    ProductSkuInfo::saleStatus, ProductSkuInfo::soldInCurrency)
                .containsExactly(
                    org.assertj.core.groups.Tuple.tuple(1L, Money.zero(USD), Money.of(3_000, USD), SaleAvailability.ON_SALE, true),
                    org.assertj.core.groups.Tuple.tuple(2L, null, null, SaleAvailability.ON_SALE, false));
            verify(priceSourceSnapshotRepositoryPort, times(1)).readByProductIdsInCurrentTransaction(List.of(PRODUCT_ID));
        }

        /**
         * 그 통화로 파는 보이는 SKU 가 하나도 없으면 상품 가격행이 있어도 404 다 — "그 통화로 팔지 않음" 을 판매 종료로 섞지 않는다.
         * ① USD 상품 가격행만 있고 USD SKU 행 0개 ② USD 가 은퇴 옵션 SKU(3)에만 있음. 두 모드 같고, 재고 · 이미지는 읽지 않는다.
         */
        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.EnumSource(PriceSourceProperties.Mode.class)
        @DisplayName("그 통화로 파는 보이는 SKU 가 없으면(SKU 행 0개 · 은퇴 SKU 만 지원) 404 PRODUCT_001 이다")
        void noVisibleSoldSkuIsNotFound(PriceSourceProperties.Mode mode) {
            for (List<SkuCurrencyPrice> usdSkuRows : List.of(List.<SkuCurrencyPrice>of(), List.of(skuPrice(213, 3, USD, 0)))) {
                givenSkus();
                given(priceSourceSnapshotRepositoryPort.readByProductIdsInCurrentTransaction(List.of(PRODUCT_ID)))
                    .willReturn(snapshot(List.of(usdProductPrice()), usdSkuRows));

                assertThatThrownBy(() -> currencyProcessor(mode).getDetail(ProductFixtures.product(PRODUCT_ID), PATH, Locale.KOREAN, USD))
                    .as("USD SKU 행 %s", usdSkuRows.size()).isInstanceOf(ProductException.class)
                    .extracting(error -> ((ProductException) error).getErrorCode()).isEqualTo(ProductErrorCode.NOT_FOUND_PRODUCT);
            }
            verifyNoInteractions(stockRepositoryPort, productImageRepositoryPort);
        }

        @Test
        @DisplayName("그 통화로 파는 SKU 가 모두 품절이면 200 이고 상단 · SKU 모두 실제 상태 SOLD_OUT 이다 — 미지원 SKU 는 판정에 넣지 않는다")
        void soldSkusAllOutOfStockIsSoldOut() {
            givenSkus();
            given(priceSourceSnapshotRepositoryPort.readByProductIdsInCurrentTransaction(List.of(PRODUCT_ID)))
                .willReturn(snapshot(List.of(usdProductPrice()), List.of(skuPrice(211, 1, USD, 0))));
            // SKU 1(USD 지원)은 재고 0, SKU 2(USD 미지원)는 재고 있음
            given(stockRepositoryPort.findAllBySkuIds(List.of(1L, 2L))).willReturn(List.of(new Stock(1, true, 0), new Stock(2, true, 5)));
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of());

            ProductDetailInfo detail = currencyProcessor(PriceSourceProperties.Mode.LEGACY)
                .getDetail(ProductFixtures.product(PRODUCT_ID), PATH, Locale.KOREAN, USD);

            assertThat(detail.saleStatus()).isEqualTo(SaleAvailability.SOLD_OUT);
            assertThat(detail.salePrice()).isEqualTo(Money.of(3_000, USD));
            assertThat(detail.skus()).extracting(ProductSkuInfo::skuId, ProductSkuInfo::saleStatus, ProductSkuInfo::soldInCurrency)
                .containsExactly(
                    org.assertj.core.groups.Tuple.tuple(1L, SaleAvailability.SOLD_OUT, true),
                    org.assertj.core.groups.Tuple.tuple(2L, SaleAvailability.ON_SALE, false));
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.EnumSource(PriceSourceProperties.Mode.class)
        @DisplayName("그 통화 상품 가격행이 없으면 해석 전에 404 PRODUCT_001 이다 — 기준통화 행이 없는 이행 전 상품도 500 이 아니다. 재고 · 이미지는 읽지 않는다")
        void noCurrencyRowIsNotFound(PriceSourceProperties.Mode mode) {
            givenSkus();
            given(priceSourceSnapshotRepositoryPort.readByProductIdsInCurrentTransaction(List.of(PRODUCT_ID)))
                .willReturn(rawSnapshot(List.of(), List.of()));

            assertThatThrownBy(() -> currencyProcessor(mode).getDetail(ProductFixtures.product(PRODUCT_ID), PATH, Locale.KOREAN, USD))
                .isInstanceOf(ProductException.class)
                .extracting(error -> ((ProductException) error).getErrorCode()).isEqualTo(ProductErrorCode.NOT_FOUND_PRODUCT);
            verifyNoInteractions(stockRepositoryPort, productImageRepositoryPort);
        }

        @Test
        @DisplayName("그 통화 행은 있지만 해석이 실패하면(LEGACY 의 drift) 기준통화 PRICE_BOOK 과 같은 고정 내부 오류 · 사유 warn 한 줄이다")
        void resolutionFailureIsSanitized() {
            givenSkus();
            given(priceSourceSnapshotRepositoryPort.readByProductIdsInCurrentTransaction(List.of(PRODUCT_ID))).willReturn(rawSnapshot(
                List.of(new ProductCurrencyPrice(101, PRODUCT_ID, Money.of(39_001, KRW), Money.of(ProductFixtures.LIST_PRICE, KRW)), usdProductPrice()),
                List.of(skuPrice(201, 1, KRW, 0), skuPrice(202, 2, KRW, 5_000), skuPrice(203, 3, KRW, 3_000), skuPrice(211, 1, USD, 0))));
            Logger logger = (Logger) LoggerFactory.getLogger(ProductDetailProcessor.class);
            ListAppender<ILoggingEvent> events = new ListAppender<>();
            events.start();
            logger.addAppender(events);
            try {
                Throwable error = catchThrowable(() -> currencyProcessor(PriceSourceProperties.Mode.LEGACY)
                    .getDetail(ProductFixtures.product(PRODUCT_ID), PATH, Locale.KOREAN, USD));

                assertThat(error).isExactlyInstanceOf(IllegalStateException.class).hasMessage("상품 상세 가격 원천을 사용할 수 없습니다").hasNoCause();
                assertThat(events.list).singleElement().satisfies(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.WARN);
                    assertThat(event.getFormattedMessage()).isEqualTo("price source unavailable for product detail. reason=LEGACY_DRIFT");
                });
                verifyNoInteractions(stockRepositoryPort, productImageRepositoryPort);
            } finally {
                logger.detachAppender(events);
                events.stop();
            }
        }

        @Test
        @DisplayName("기준통화를 명시하면 미지정과 같은 경로 · 같은 값이고 모든 SKU 가 soldInCurrency=true 다 — LEGACY 는 snapshot 을 읽지 않는다")
        void baseCurrencyReusesUnspecifiedPath() {
            givenSkus();
            given(stockRepositoryPort.findAllBySkuIds(List.of(1L, 2L))).willReturn(ProductFixtures.stocks(1, 2));
            given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of());
            ProductDetailProcessor processor = currencyProcessor(PriceSourceProperties.Mode.LEGACY);

            ProductDetailInfo unspecified = processor.getDetail(ProductFixtures.product(PRODUCT_ID), PATH, Locale.KOREAN, null);
            ProductDetailInfo explicit = processor.getDetail(ProductFixtures.product(PRODUCT_ID), PATH, Locale.KOREAN, KRW);

            assertThat(unspecified.skus()).extracting(ProductSkuInfo::soldInCurrency).containsOnlyNulls();
            assertThat(explicit.skus()).extracting(ProductSkuInfo::soldInCurrency).containsOnly(true);
            assertThat(explicit.skus()).extracting(ProductSkuInfo::skuId, ProductSkuInfo::additionalPrice, ProductSkuInfo::salePrice, ProductSkuInfo::saleStatus)
                .containsExactlyElementsOf(unspecified.skus().stream()
                    .map(sku -> org.assertj.core.groups.Tuple.tuple(sku.skuId(), sku.additionalPrice(), sku.salePrice(), sku.saleStatus())).toList());
            assertThat(explicit).usingRecursiveComparison().ignoringFields("skus").isEqualTo(unspecified);
            verifyNoInteractions(priceSourceSnapshotRepositoryPort);
        }

        private void givenSkus() {
            given(productOptionRepositoryPort.findGroupsByProductId(PRODUCT_ID)).willReturn(List.of(
                ProductFixtures.group(SIZE, PRODUCT_ID, "사이즈", 1),
                ProductFixtures.group(COLOR, PRODUCT_ID, "색상", 2)
            ));
            given(productOptionRepositoryPort.findValuesByProductId(PRODUCT_ID)).willReturn(List.of(
                ProductFixtures.value(5011, COLOR, PRODUCT_ID, "쪽빛", 1),
                ProductFixtures.value(9001, SIZE, PRODUCT_ID, "M", 1),
                ProductFixtures.retiredValue(5012, COLOR, PRODUCT_ID, "아이보리", 2),
                ProductFixtures.value(9002, SIZE, PRODUCT_ID, "L", 2)
            ));
            given(skuRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(legacySkus());
        }

        private List<com.commercefoundry.domainlayer.product.domain.model.Sku> legacySkus() {
            return List.of(
                ProductFixtures.sku(1, PRODUCT_ID, "5011,9001", 0, SaleStatus.ON_SALE),
                ProductFixtures.sku(2, PRODUCT_ID, "5011,9002", 5_000, SaleStatus.ON_SALE),
                ProductFixtures.sku(3, PRODUCT_ID, "5012,9001", 3_000, SaleStatus.STOP_SELLING)
            );
        }

        /** 원천 — legacy 와 같은 값의 기준통화(KRW) 행 전부와 주어진 추가 통화 행. */
        private PriceSourceSnapshotQueryResult snapshot(List<ProductCurrencyPrice> additionalProductPrices, List<SkuCurrencyPrice> additionalSkuPrices) {
            List<ProductCurrencyPrice> productPrices = new java.util.ArrayList<>(List.of(
                new ProductCurrencyPrice(101, PRODUCT_ID, Money.of(ProductFixtures.BASE_PRICE, KRW), Money.of(ProductFixtures.LIST_PRICE, KRW))));
            productPrices.addAll(additionalProductPrices);
            List<SkuCurrencyPrice> skuPrices = new java.util.ArrayList<>(List.of(skuPrice(201, 1, KRW, 0), skuPrice(202, 2, KRW, 5_000), skuPrice(203, 3, KRW, 3_000)));
            skuPrices.addAll(additionalSkuPrices);
            return rawSnapshot(productPrices, skuPrices);
        }

        /** 원천 — 주어진 가격행만. */
        private PriceSourceSnapshotQueryResult rawSnapshot(List<ProductCurrencyPrice> productPrices, List<SkuCurrencyPrice> skuPrices) {
            return new PriceSourceSnapshotQueryResult(List.of(PRODUCT_ID), List.of(ProductFixtures.product(PRODUCT_ID)), legacySkus(), productPrices, skuPrices);
        }

        private ProductCurrencyPrice usdProductPrice() {
            return new ProductCurrencyPrice(102, PRODUCT_ID, Money.of(3_000, USD), Money.of(3_500, USD));
        }

        private SkuCurrencyPrice skuPrice(long id, long skuId, CurrencyCode currency, long amount) {
            return new SkuCurrencyPrice(id, skuId, Money.of(amount, currency));
        }

        private ProductDetailProcessor currencyProcessor(PriceSourceProperties.Mode mode) {
            return new ProductDetailProcessor(
                productRepositoryPort, productOptionRepositoryPort, skuRepositoryPort, stockRepositoryPort, productImageRepositoryPort, productCustomOrderFieldRepositoryPort,
                new StoreProperties(features(false, false, false), List.of(KRW, USD)), priceSourceSnapshotRepositoryPort, new PriceSourceProperties(mode),
                productContentBlockRepositoryPort
            );
        }
    }

    private ProductDetailProcessor processor(boolean customOrderFeature) {
        return processor(features(customOrderFeature, false, false));
    }

    private ProductDetailProcessor processor(StoreProperties.Features features) {
        return processor(features, PriceSourceProperties.Mode.LEGACY);
    }

    private ProductDetailProcessor processor(StoreProperties.Features features, PriceSourceProperties.Mode mode) {
        return new ProductDetailProcessor(
            productRepositoryPort, productOptionRepositoryPort, skuRepositoryPort, stockRepositoryPort, productImageRepositoryPort, productCustomOrderFieldRepositoryPort,
            new StoreProperties(features), priceSourceSnapshotRepositoryPort, new PriceSourceProperties(mode), productContentBlockRepositoryPort
        );
    }

    private static StoreProperties.Features features(boolean customOrder, boolean preorder, boolean productVideo) {
        return new StoreProperties.Features(customOrder, preorder, productVideo, false);
    }

    /** 포트 계약대로 노출 순서 → 아이디 오름차순으로 준다. 값은 그룹을 가리지 않고 한 줄로 정렬돼 온다. */
    private void givenOptions() {
        given(productOptionRepositoryPort.findGroupsByProductId(PRODUCT_ID)).willReturn(List.of(
            ProductFixtures.group(SIZE, PRODUCT_ID, "사이즈", 1),
            ProductFixtures.group(COLOR, PRODUCT_ID, "색상", 2)
        ));
        given(productOptionRepositoryPort.findValuesByProductId(PRODUCT_ID)).willReturn(List.of(
            ProductFixtures.value(5011, COLOR, PRODUCT_ID, "쪽빛", 1),
            ProductFixtures.value(9001, SIZE, PRODUCT_ID, "M", 1),
            ProductFixtures.value(5012, COLOR, PRODUCT_ID, "아이보리", 2),
            ProductFixtures.value(9002, SIZE, PRODUCT_ID, "L", 2)
        ));
    }

    /** 사이즈 M · 색상 쪽빛과 은퇴한 색상 값 아이보리(5012). */
    private void givenOptionsWithRetiredValue() {
        given(productOptionRepositoryPort.findGroupsByProductId(PRODUCT_ID)).willReturn(List.of(
            ProductFixtures.group(SIZE, PRODUCT_ID, "사이즈", 1),
            ProductFixtures.group(COLOR, PRODUCT_ID, "색상", 2)
        ));
        given(productOptionRepositoryPort.findValuesByProductId(PRODUCT_ID)).willReturn(List.of(
            ProductFixtures.value(5011, COLOR, PRODUCT_ID, "쪽빛", 1),
            ProductFixtures.value(9001, SIZE, PRODUCT_ID, "M", 1),
            ProductFixtures.retiredValue(5012, COLOR, PRODUCT_ID, "아이보리", 2)
        ));
    }

    private void givenNoOptionsSkusOrImages() {
        givenNoOptionsOrSkus();
        given(productImageRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of());
    }

    private void givenNoOptionsOrSkus() {
        given(productOptionRepositoryPort.findGroupsByProductId(PRODUCT_ID)).willReturn(List.of());
        given(productOptionRepositoryPort.findValuesByProductId(PRODUCT_ID)).willReturn(List.of());
        given(skuRepositoryPort.findAllByProductId(PRODUCT_ID)).willReturn(List.of());
    }
}
