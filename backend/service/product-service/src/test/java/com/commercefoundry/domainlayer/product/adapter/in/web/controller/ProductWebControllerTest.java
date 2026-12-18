package com.commercefoundry.domainlayer.product.adapter.in.web.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.mock;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import com.commercefoundry.common.web.servlet.FallbackErrorAutoConfiguration;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.CategoryPathItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.CustomOrderFieldItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.CustomOrderItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.ProductSkuItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.item.ProductThumbnailItem;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.ProductDetailResponse;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.ProductListItemResponse;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.model.ProductSortType;
import com.commercefoundry.domainlayer.product.application.port.in.ProductWebUseCase;
import com.commercefoundry.domainlayer.category.application.service.processor.CategoryProcessor;
import com.commercefoundry.domainlayer.product.adapter.in.web.presenter.ProductWebPresenter;
import com.commercefoundry.domainlayer.product.application.port.out.PriceSourceSnapshotRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductOptionRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductImageRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductCustomOrderFieldRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.SkuRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.StockRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.query.ProductListQueryResult;
import com.commercefoundry.domainlayer.product.application.port.out.query.SkuAggregateQueryResult;
import com.commercefoundry.domainlayer.product.application.service.ProductWebFacade;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductListProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.StoreCurrencyProcessor;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.domainlayer.product.domain.model.Sku;
import com.commercefoundry.domainlayer.product.domain.model.SkuOptionKey;
import com.commercefoundry.domainlayer.product.domain.model.Stock;
import com.commercefoundry.domainlayer.product.support.ProductFixtures;
import com.commercefoundry.global.properties.PriceSourceProperties;
import com.commercefoundry.global.properties.StoreProperties;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.persistence.dto.SliceResponse;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.SliceImpl;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * 고객 상품 API 의 HTTP 계약 — 봉투 모양 · 기본 파라미터 · 오류 코드. 슬라이스라 {@code *BeansConfig} 가 빠지므로 보안 구성을 직접 import 한다
 * ({@code bootstrap-conventions.md} 보안 스모크 테스트). 요청은 모두 토큰 없이(익명) 보낸다 — 공개 API 다.
 */
@WebMvcTest(ProductWebController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
@ImportAutoConfiguration(FallbackErrorAutoConfiguration.class)
class ProductWebControllerTest {

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private ProductWebUseCase productWebUseCase;

    @Test
    void sequentialRequestsTranslateTextAndSaleStatusThroughActualFacadeProcessorsAndPresenter() throws Exception {
        var products = mock(ProductRepositoryPort.class);
        var skus = mock(SkuRepositoryPort.class);
        var images = mock(ProductImageRepositoryPort.class);
        var stocks = mock(StockRepositoryPort.class);
        var options = mock(ProductOptionRepositoryPort.class);
        given(options.findGroupsByProductId(1)).willReturn(List.of(
            new com.commercefoundry.domainlayer.product.domain.model.OptionGroup(20, 1, "group-ko", 0, null, "Color"),
            new com.commercefoundry.domainlayer.product.domain.model.OptionGroup(21, 1, "fallback-group", 1, null, " ")));
        given(options.findValuesByProductId(1)).willReturn(List.of(
            new com.commercefoundry.domainlayer.product.domain.model.OptionValue(30, 20, 1, "value-ko", 0, null, "Blue"),
            new com.commercefoundry.domainlayer.product.domain.model.OptionValue(31, 20, 1, "fallback-value", 1, null, null),
            new com.commercefoundry.domainlayer.product.domain.model.OptionValue(32, 21, 1, "other-ko", 0, null, "Other")));
        var fields = mock(ProductCustomOrderFieldRepositoryPort.class);
        var store = new StoreProperties(null);
        var product = new Product(1, 11, "저고리", "한국어 요약", "<p>설명</p>", SaleStatus.ON_SALE, true,
            Money.of(39_000, CurrencyCode.KRW), null, null, false, null, null, false, null, 0L, null, null, "Jacket", null, null);
        var usdProduct = new Product(2, 11, "번역 없는 상품", null, null, SaleStatus.ON_SALE, true,
            Money.of(1_237, CurrencyCode.USD), null, null, false, null, null, false, null, 0L, null, null, null, null, null);
        given(products.findVisibleById(1L)).willReturn(Optional.of(product));
        given(products.findVisibleById(2L)).willReturn(Optional.of(usdProduct));
        given(products.searchVisible(any())).willReturn(new SliceImpl<>(List.of(
            new ProductListQueryResult(1, "저고리", 39_000, CurrencyCode.KRW, null, null, SaleStatus.ON_SALE, false, false, "Jacket"),
            new ProductListQueryResult(2, "번역 없는 상품", 1_237, CurrencyCode.USD, null, null, SaleStatus.ON_SALE, false, false, null)
        ), PageRequest.of(0, 20), false));
        given(skus.aggregateByProductIds(anyCollection())).willReturn(List.of(
            new SkuAggregateQueryResult(1, true, true, 0L, 0L, 3), new SkuAggregateQueryResult(2, true, true, 0L, 0L, 1)));
        given(skus.findAllByProductId(1)).willReturn(List.of(
            ProductFixtures.sku(10, 1, "", 0, SaleStatus.ON_SALE), ProductFixtures.sku(11, 1, "", 0, SaleStatus.ON_SALE),
            ProductFixtures.sku(12, 1, "", 0, SaleStatus.STOP_SELLING)));
        given(skus.findAllByProductId(2)).willReturn(List.of(
            new Sku(20, 2, SkuOptionKey.fromStored(""), Money.of(0, CurrencyCode.USD), SaleStatus.ON_SALE, null, null)));
        given(stocks.findAllBySkuIds(List.of(10L, 11L, 12L)))
            .willReturn(List.of(new Stock(10, true, 5), new Stock(11, true, 0), new Stock(12, true, 5)));
        given(stocks.findAllBySkuIds(List.of(20L))).willReturn(List.of(new Stock(20, true, 5)));
        var facade = new ProductWebFacade(mock(CategoryProcessor.class), new ProductListProcessor(products, skus, images, store),
            new ProductDetailProcessor(products, options, skus, stocks, images, fields, store,
                mock(PriceSourceSnapshotRepositoryPort.class), new PriceSourceProperties(null),
                mock(com.commercefoundry.domainlayer.product.application.port.out.ProductContentBlockRepositoryPort.class)),
            new StoreCurrencyProcessor(store), new ProductWebPresenter());
        // Reuse this MVC slice: only the mocked entry port delegates; the entire customer read/formatting path is real.
        given(productWebUseCase.searchProducts(null, null, ProductSortType.NEWEST, 0, 20, null))
            .willAnswer(invocation -> facade.searchProducts(null, null, ProductSortType.NEWEST, 0, 20));
        given(productWebUseCase.getProduct(1L, null)).willAnswer(invocation -> facade.getProduct(1));
        given(productWebUseCase.getProduct(2L, null)).willAnswer(invocation -> facade.getProduct(2));

        for (String language : new String[]{"en-US", null, "en-GB", "fr", "ko", "", null}) {
            boolean english = language != null && language.startsWith("en");
            var listRequest = mvc.get().uri("/api/v1/products");
            var detailRequest = mvc.get().uri("/api/v1/products/1");
            var usdDetailRequest = mvc.get().uri("/api/v1/products/2");
            if (language != null) {
                listRequest.header("Accept-Language", language);
                detailRequest.header("Accept-Language", language);
                usdDetailRequest.header("Accept-Language", language);
            }
            var list = listRequest.exchange();
            var detail = detailRequest.exchange();
            var usdDetail = usdDetailRequest.exchange();
            assertThat(list).hasStatusOk();
            assertThat(detail).hasStatusOk();
            assertThat(detail).bodyJson().extractingPath("$.dataBody.optionGroups[0].name").isEqualTo(english ? "Color" : "group-ko");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.optionGroups[0].values[0].name").isEqualTo(english ? "Blue" : "value-ko");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.optionGroups[0].values[1].name").isEqualTo("fallback-value");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.optionGroups[1].name").isEqualTo("fallback-group");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.optionGroups[1].values[0].name").isEqualTo(english ? "Other" : "other-ko");
            assertThat(detail.getResponse().getContentAsString()).doesNotContain("nameEn");
            // 콘텐츠 블록(#810)이 없는 상품은 필드가 빠지지 않고 빈 배열이다 — 화면은 지금 구성 그대로다
            assertThat(detail).bodyJson().extractingPath("$.dataBody.contentBlocks").isEqualTo(List.of());
            assertThat(list.getResponse().getHeader("Vary")).contains("Accept-Language");
            assertThat(detail.getResponse().getHeader("Vary")).contains("Accept-Language");
            assertThat(list).bodyJson().extractingPath("$.dataBody.contents[0].name").isEqualTo(english ? "Jacket" : "저고리");
            assertThat(list).bodyJson().extractingPath("$.dataBody.contents[1].name").isEqualTo("번역 없는 상품");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.name").isEqualTo(english ? "Jacket" : "저고리");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.summary").isEqualTo("한국어 요약");
            assertThat(list).bodyJson().extractingPath("$.dataBody.contents[0].saleStatus.code").isEqualTo("ON_SALE");
            assertThat(list).bodyJson().extractingPath("$.dataBody.contents[0].saleStatus.name").isEqualTo(english ? "Available" : "판매중");
            assertThat(list).bodyJson().extractingPath("$.dataBody.contents[0].saleStatus.description")
                .isEqualTo(english ? "This item is available for purchase." : "구매할 수 있습니다.");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.saleStatus.code").isEqualTo("ON_SALE");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.saleStatus.name").isEqualTo(english ? "Available" : "판매중");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.saleStatus.description")
                .isEqualTo(english ? "This item is available for purchase." : "구매할 수 있습니다.");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.skus[0].saleStatus.code").isEqualTo("ON_SALE");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.skus[0].saleStatus.name").isEqualTo(english ? "Available" : "판매중");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.skus[1].saleStatus.code").isEqualTo("SOLD_OUT");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.skus[1].saleStatus.name").isEqualTo(english ? "Sold out" : "품절");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.skus[1].saleStatus.description")
                .isEqualTo(english ? "This item is out of stock." : "재고가 모두 소진되었습니다.");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.skus[2].saleStatus.code").isEqualTo("STOP_SELLING");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.skus[2].saleStatus.name").isEqualTo(english ? "No longer sold" : "판매 종료");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.skus[2].saleStatus.description")
                .isEqualTo(english ? "This item is no longer sold." : "판매가 종료된 상품입니다.");
            assertThat(detail).bodyJson().extractingPath("$.dataBody.skus[1].saleStatus").asMap().containsOnlyKeys("code", "name", "description");
            // 통화 미지정(#20 C1) — 실제 Facade · Presenter 를 거친 SKU 에도 soldInCurrency 키가 없다(NON_NULL)
            for (int index = 0; index < 3; index++) {
                assertThat(detail).bodyJson().extractingPath("$.dataBody.skus[" + index + "]").asMap()
                    .containsOnlyKeys("skuId", "optionValueIds", "additionalPrice", "salePrice", "saleStatus");
            }
            var krw = Map.of("amount", 39_000, "currency", "KRW");
            assertThat(list).bodyJson().extractingPath("$.dataBody.contents[0].salePrice").isEqualTo(krw);
            assertThat(detail).bodyJson().extractingPath("$.dataBody.salePrice").isEqualTo(krw);
            assertThat(detail).bodyJson().extractingPath("$.dataBody.skus[1].salePrice").isEqualTo(krw);

            var usd = Map.of("amount", 1_237, "currency", "USD");
            assertThat(usdDetail).hasStatusOk();
            assertThat(usdDetail.getResponse().getHeader("Vary")).contains("Accept-Language");
            assertThat(usdDetail).bodyJson().extractingPath("$.dataBody.name").isEqualTo("번역 없는 상품");
            assertThat(usdDetail).bodyJson().extractingPath("$.dataBody.saleStatus.name").isEqualTo(english ? "Available" : "판매중");
            assertThat(list).bodyJson().extractingPath("$.dataBody.contents[1].productId").isEqualTo("2");
            assertThat(list).bodyJson().extractingPath("$.dataBody.contents[1].salePrice").isEqualTo(usd);
            assertThat(usdDetail).bodyJson().extractingPath("$.dataBody.productId").isEqualTo("2");
            assertThat(usdDetail).bodyJson().extractingPath("$.dataBody.salePrice").isEqualTo(usd);
            assertThat(usdDetail).bodyJson().extractingPath("$.dataBody.skus[0].skuId").isEqualTo("20");
            assertThat(usdDetail).bodyJson().extractingPath("$.dataBody.skus[0].salePrice").isEqualTo(usd);
        }
    }

    @Test
    void acceptLanguageReachesLocaleContextAndResponseVariesByLanguage() {
        AtomicReference<Locale> seen = new AtomicReference<>();
        given(productWebUseCase.searchProducts(null, null, ProductSortType.NEWEST, 0, 20, null)).willAnswer(invocation -> {
            seen.set(LocaleContextHolder.getLocale());
            return new SliceResponse<>(List.of(), false);
        });

        MvcTestResult result = mvc.get().uri("/api/v1/products").header("Accept-Language", "en-US").exchange();

        assertThat(result).hasStatusOk();
        assertThat(seen.get().getLanguage()).isEqualTo("en");
        assertThat(result.getResponse().getHeader("Vary")).contains("Accept-Language");
    }

    @Test
    void noLanguageHeaderUsesKoreanByDefault() {
        AtomicReference<Locale> seen = new AtomicReference<>();
        given(productWebUseCase.searchProducts(null, null, ProductSortType.NEWEST, 0, 20, null)).willAnswer(invocation -> {
            seen.set(LocaleContextHolder.getLocale());
            return new SliceResponse<>(List.of(), false);
        });

        assertThat(mvc.get().uri("/api/v1/products").exchange()).hasStatusOk();

        assertThat(seen.get().getLanguage()).isEqualTo("ko");
    }

    @Test
    @DisplayName("목록은 익명으로 200 이고 Response<SliceResponse> 봉투다 — 아이디는 문자열, 금액은 {amount, currency}")
    void listEnvelope() {
        ProductListItemResponse item = ProductListItemResponse.builder()
            .productId("4611686018427387904")
            .name("저고리")
            .salePrice(MoneyItem.of(39_000, "KRW"))
            .hasOptionSurcharge(true)
            .saleStatus(CodeNameDescriptionMetadata.of("ON_SALE", "판매중", "구매할 수 있습니다."))
            .customOrder(false)
            .build();
        given(productWebUseCase.searchProducts(null, null, ProductSortType.NEWEST, 0, 20, null)).willReturn(new SliceResponse<>(List.of(item), true));

        MvcTestResult result = mvc.get().uri("/api/v1/products").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.hasNext").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].productId").isEqualTo("4611686018427387904");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].salePrice.amount").isEqualTo(39_000);
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].salePrice.currency").isEqualTo("KRW");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].saleStatus.code").isEqualTo("ON_SALE");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].listPrice").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].thumbnail").isNull();
    }

    /** FE 가 타입으로 분기하는 칸 — boolean 은 JSON boolean, 할인율은 숫자 또는 null, 정가는 할인율과 함께 객체 또는 null 이다. */
    @Test
    @DisplayName("목록 JSON 타입 계약 — hasOptionSurcharge · customOrder 는 boolean, discountRate 는 number|null, listPrice 는 할인율과 함께 객체|null")
    void listJsonContract() {
        CodeNameDescriptionMetadata onSale = CodeNameDescriptionMetadata.of("ON_SALE", "판매중", "구매할 수 있습니다.");
        ProductListItemResponse discounted = ProductListItemResponse.builder()
            .productId("1").name("할인").salePrice(MoneyItem.of(39_000, "KRW")).listPrice(MoneyItem.of(45_000, "KRW")).discountRate(13)
            .hasOptionSurcharge(true).saleStatus(onSale).customOrder(true)
            .build();
        ProductListItemResponse regular = ProductListItemResponse.builder()
            .productId("2").name("정가").salePrice(MoneyItem.of(39_000, "KRW")).hasOptionSurcharge(false).saleStatus(onSale).customOrder(false)
            .build();
        given(productWebUseCase.searchProducts(null, null, ProductSortType.NEWEST, 0, 20, null)).willReturn(new SliceResponse<>(List.of(discounted, regular), false));

        MvcTestResult result = mvc.get().uri("/api/v1/products").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].productId").asString().isEqualTo("1");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].hasOptionSurcharge").asBoolean().isTrue();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].customOrder").asBoolean().isTrue();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].discountRate").asNumber().isEqualTo(13);
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].listPrice.amount").asNumber().isEqualTo(45_000);
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].listPrice.currency").asString().isEqualTo("KRW");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[1].hasOptionSurcharge").asBoolean().isFalse();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[1].customOrder").asBoolean().isFalse();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[1].discountRate").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[1].listPrice").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.hasNext").asBoolean().isFalse();
    }

    /** 맞춤 제작 치수(min · max · step)는 BigDecimal 이지만 JSON 숫자로 나간다 — 문자열이면 FE 입력 검증이 깨진다. */
    @Test
    @DisplayName("상세 JSON 타입 계약 — fields[].min · step 은 JSON 숫자, optionValueIds 는 문자열 배열, thumbnail.imageId 는 문자열")
    void detailJsonContract() {
        CodeNameDescriptionMetadata onSale = CodeNameDescriptionMetadata.of("ON_SALE", "판매중", "구매할 수 있습니다.");
        given(productWebUseCase.getProduct(7301L, null)).willReturn(ProductDetailResponse.builder()
            .productId("4611686018427387904")
            .name("저고리")
            .categoryPath(List.of(CategoryPathItem.builder().categoryId("101").name("상의").build()))
            .thumbnail(ProductThumbnailItem.builder().imageId("88000").url("https://cdn.example.com/t.jpg").width(600).height(null).altText(null).build())
            .images(List.of())
            .salePrice(MoneyItem.of(39_000, "KRW"))
            .saleStatus(onSale)
            .maxQuantityPerOrder(10)
            .optionGroups(List.of())
            .skus(List.of(ProductSkuItem.builder()
                .skuId("9001").optionValueIds(List.of("5011", "5021"))
                .additionalPrice(MoneyItem.of(0, "KRW")).salePrice(MoneyItem.of(39_000, "KRW")).saleStatus(onSale)
                .build()))
            .customOrder(CustomOrderItem.builder().notice("고지").leadTimeDays(14).fields(List.of(CustomOrderFieldItem.builder()
                .fieldKey("chest").label("가슴둘레").inputType("NUMBER").unit("cm").required(true)
                .min(new BigDecimal("60")).max(new BigDecimal("150")).step(new BigDecimal("0.5"))
                .build())).build())
            .build());

        MvcTestResult result = mvc.get().uri("/api/v1/products/7301").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.productId").asString().isEqualTo("4611686018427387904");
        assertThat(result).bodyJson().extractingPath("$.dataBody.categoryPath[0].categoryId").asString().isEqualTo("101");
        assertThat(result).bodyJson().extractingPath("$.dataBody.thumbnail.imageId").asString().isEqualTo("88000");
        assertThat(result).bodyJson().extractingPath("$.dataBody.thumbnail.height").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.skus[0].skuId").asString().isEqualTo("9001");
        assertThat(result).bodyJson().extractingPath("$.dataBody.skus[0].optionValueIds").asArray().containsExactly("5011", "5021");
        // 통화를 안 보낸 응답에는 soldInCurrency 키 자체가 없다(NON_NULL) — 기존 FE · 캐시 바이트가 그대로다 (#20 C1)
        assertThat(result).bodyJson().extractingPath("$.dataBody.skus[0]").asMap()
            .containsOnlyKeys("skuId", "optionValueIds", "additionalPrice", "salePrice", "saleStatus");
        assertThat(result).bodyJson().extractingPath("$.dataBody.maxQuantityPerOrder").asNumber().isEqualTo(10);
        assertThat(result).bodyJson().extractingPath("$.dataBody.customOrder.leadTimeDays").asNumber().isEqualTo(14);
        assertThat(result).bodyJson().extractingPath("$.dataBody.customOrder.fields[0].inputType").asString().isEqualTo("NUMBER");
        assertThat(result).bodyJson().extractingPath("$.dataBody.customOrder.fields[0].required").asBoolean().isTrue();
        assertThat(result).bodyJson().extractingPath("$.dataBody.customOrder.fields[0].min").asNumber()
            .satisfies(min -> assertThat(new BigDecimal(min.toString())).isEqualByComparingTo("60"));
        assertThat(result).bodyJson().extractingPath("$.dataBody.customOrder.fields[0].step").asNumber()
            .satisfies(step -> assertThat(new BigDecimal(step.toString())).isEqualByComparingTo("0.5"));
        assertThat(result).bodyJson().extractingPath("$.dataBody.customOrder.fields[0].helpText").isNull();
    }

    @Test
    @DisplayName("파라미터를 주면 그대로 넘긴다")
    void listPassesParameters() {
        given(productWebUseCase.searchProducts(null, 101L, ProductSortType.PRICE_DESC, 3, 100, null)).willReturn(new SliceResponse<>(List.of(), false));

        assertThat(mvc.get().uri("/api/v1/products?categoryId=101&sortType=PRICE_DESC&page=3&size=100")).hasStatusOk();
        verify(productWebUseCase).searchProducts(null, 101L, ProductSortType.PRICE_DESC, 3, 100, null);
    }

    @Test
    @DisplayName("검색어는 원문 그대로 유스케이스에 넘긴다 — 100자는 받는다(공백 정리는 조회 조건이 한다)")
    void listPassesKeyword() {
        String longest = "가".repeat(100);
        given(productWebUseCase.searchProducts(any(), any(), any(), anyInt(), anyInt(), any()))
            .willReturn(new SliceResponse<>(List.of(), false));

        assertThat(mvc.get().uri("/api/v1/products").param("keyword", " 린넨 저고리 ").param("categoryId", "101")).hasStatusOk();
        assertThat(mvc.get().uri("/api/v1/products").param("keyword", longest)).hasStatusOk();

        verify(productWebUseCase).searchProducts(" 린넨 저고리 ", 101L, ProductSortType.NEWEST, 0, 20, null);
        verify(productWebUseCase).searchProducts(longest, null, ProductSortType.NEWEST, 0, 20, null);
    }

    @Test
    @DisplayName("검색어가 100자를 넘으면 400 · PRODUCT_139 이고 유스케이스를 부르지 않는다")
    void listKeywordTooLong() {
        MvcTestResult result = mvc.get().uri("/api/v1/products").param("keyword", "가".repeat(101)).exchange();

        assertBadRequest(result, "PRODUCT_139", "keyword");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage").isEqualTo("keyword 는 100자 이하여야 합니다.");
        verifyNoInteractions(productWebUseCase);
    }

    @ParameterizedTest(name = "{0}={1} → {2}")
    @CsvSource({
        "size, 101, PRODUCT_102",
        "size, 0, PRODUCT_102",
        "page, -1, PRODUCT_101",
        "sortType, FOO, PRODUCT_198",
        "page, abc, PRODUCT_198",
        "categoryId, abc, PRODUCT_198"
    })
    @DisplayName("잘못된 목록 파라미터는 400 · 필드별 코드이고 fieldErrors 가 그 파라미터를 짚는다")
    void listInvalidParameter(String name, String value, String code) {
        MvcTestResult result = mvc.get().uri("/api/v1/products").param(name, value).exchange();

        assertBadRequest(result, code, name);
        verifyNoInteractions(productWebUseCase);
    }

    @Test
    @DisplayName("상세는 익명으로 200 이고 Response 봉투다")
    void detailEnvelope() {
        given(productWebUseCase.getProduct(7301L, null)).willReturn(ProductDetailResponse.builder()
            .productId("7301")
            .name("저고리")
            .categoryPath(List.of())
            .images(List.of())
            .salePrice(MoneyItem.of(39_000, "KRW"))
            .saleStatus(CodeNameDescriptionMetadata.of("STOP_SELLING", "판매 종료", "판매가 종료된 상품입니다."))
            .optionGroups(List.of())
            .skus(List.of())
            .build());

        MvcTestResult result = mvc.get().uri("/api/v1/products/7301").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath("$.dataBody.productId").isEqualTo("7301");
        assertThat(result).bodyJson().extractingPath("$.dataBody.saleStatus.code").isEqualTo("STOP_SELLING");
        assertThat(result).bodyJson().extractingPath("$.dataBody.customOrder").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.skus").asArray().isEmpty();
    }

    @Test
    @DisplayName("없거나 숨긴 상품은 404 · PRODUCT_001 이고 fieldErrors · dataBody 는 null 이다")
    void detailNotFound() {
        given(productWebUseCase.getProduct(7301L, null)).willThrow(new ProductException(ProductErrorCode.NOT_FOUND_PRODUCT));

        MvcTestResult result = mvc.get().uri("/api/v1/products/7301").exchange();

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("PRODUCT_001");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage").isEqualTo("존재하지 않는 상품입니다.");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    @Test
    @DisplayName("기준통화 가격행 누락으로 상세 유스케이스가 실패하면 공개 HTTP는 500 · COMMON_000 봉투를 반환한다")
    void detailPriceSourceFailureUsesTheCommonErrorEnvelope() {
        // 가격행 누락에서 예외가 발생하는 경로는 PriceSourceSnapshotIntegrationTest가 검증한다.
        given(productWebUseCase.getProduct(7301L, null)).willThrow(new IllegalStateException("synthetic price source failure"));

        MvcTestResult result = mvc.get().uri("/api/v1/products/7301").header("Accept-Language", "en-US").exchange();

        assertThat(result).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("COMMON_000");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage")
            .isEqualTo("일시적인 오류가 발생했습니다. 잠시 후 다시 시도해주세요.");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    /**
     * #20 C1 — {@code ?currency=} 판정은 실제 Facade · Processor 가 한다(목록은 {@code store.selectable-currencies}). 고를 수 없는 통화는 상품을 읽기 전에
     * 400 {@code PRODUCT_009} 다 — 빈 값 · 소문자 · 앞뒤 공백 · 모르는 통화 · 목록 밖 통화 · 목록이 비어 꺼진 기능 모두.
     */
    @ParameterizedTest(name = "목록 [{0}] · currency=\"{1}\" → 400 PRODUCT_009")
    @CsvSource(value = {
        "KRW;USD | ''",
        "KRW;USD | ' '",
        "KRW;USD | usd",
        "KRW;USD | Usd",
        "KRW;USD | ' USD'",
        "KRW;USD | EUR",
        "KRW;USD | USD,KRW",
        "KRW | USD",
        "'' | USD",
        "'' | KRW"
    }, delimiter = '|')
    @DisplayName("고를 수 없는 통화는 400 · PRODUCT_009 이고 상품을 읽지 않는다")
    void detailUnsupportedCurrency(String selectable, String currency) {
        var products = mock(ProductRepositoryPort.class);
        var facade = currencyFacade(products, selectable);
        given(productWebUseCase.getProduct(org.mockito.ArgumentMatchers.eq(7301L), any()))
            .willAnswer(invocation -> facade.getProduct(7301L, invocation.getArgument(1)));

        MvcTestResult result = mvc.get().uri("/api/v1/products/7301").param("currency", currency).exchange();

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("PRODUCT_009");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage").isEqualTo("지원하지 않는 통화입니다.");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
        verifyNoInteractions(products);
    }

    @Test
    @DisplayName("currency 원문은 그대로 유스케이스에 넘기고, 생략하면 null 이다 (#20 C1)")
    void detailPassesCurrencyThrough() {
        given(productWebUseCase.getProduct(org.mockito.ArgumentMatchers.eq(7301L), any())).willThrow(new ProductException(ProductErrorCode.NOT_FOUND_PRODUCT));

        mvc.get().uri("/api/v1/products/7301").param("currency", "USD").exchange();
        mvc.get().uri("/api/v1/products/7301").exchange();

        verify(productWebUseCase).getProduct(7301L, "USD");
        verify(productWebUseCase).getProduct(7301L, null);
    }

    /**
     * #20 C2 — 목록도 상세와 같은 판정이다. 고를 수 없는 통화는 카테고리 · 상품을 읽기 전에 400 {@code PRODUCT_009} 다.
     * {@code +} 로 나눈 값은 같은 이름의 파라미터를 여러 번 보낸다 — Spring 이 {@code String} 하나로 쉼표로 이어 묶으므로({@code "USD,KRW"}) 고를 수 없는 통화다.
     */
    @ParameterizedTest(name = "목록 [{0}] · currency=\"{1}\" → 400 PRODUCT_009")
    @CsvSource(value = {
        "KRW;USD | ''",
        "KRW;USD | usd",
        "KRW;USD | ' USD'",
        "KRW;USD | EUR",
        "KRW;USD | USD+KRW",
        "KRW | USD",
        "'' | KRW"
    }, delimiter = '|')
    @DisplayName("목록 — 고를 수 없는 통화(반복 파라미터 포함)는 400 · PRODUCT_009 이고 상품을 읽지 않는다")
    void listUnsupportedCurrency(String selectable, String currency) {
        var products = mock(ProductRepositoryPort.class);
        var facade = currencyFacade(products, selectable);
        String[] values = currency.split("\\+", -1);
        given(productWebUseCase.searchProducts(any(), any(), any(), anyInt(), anyInt(), any()))
            .willAnswer(invocation -> facade.searchProducts(null, 101L, ProductSortType.NEWEST, 0, 20, invocation.getArgument(5)));

        MvcTestResult result = mvc.get().uri("/api/v1/products").param("categoryId", "101").param("currency", values).exchange();

        verify(productWebUseCase).searchProducts(null, 101L, ProductSortType.NEWEST, 0, 20, String.join(",", values));

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("PRODUCT_009");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage").isEqualTo("지원하지 않는 통화입니다.");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
        assertThat(result.getResponse().getHeaders("Cache-Control")).noneMatch(value -> value.contains("public"));
        verifyNoInteractions(products);
    }

    @Test
    @DisplayName("목록 — 파라미터 검증 오류가 통화 판정보다 먼저다: 잘못된 page 와 잘못된 통화를 함께 보내면 400 PRODUCT_101 이다")
    void listValidationComesBeforeCurrency() {
        MvcTestResult result = mvc.get().uri("/api/v1/products").param("page", "-1").param("currency", "usd").exchange();

        assertBadRequest(result, "PRODUCT_101", "page");
        verifyNoInteractions(productWebUseCase);
    }

    @Test
    @DisplayName("목록 — currency 원문은 그대로 유스케이스에 넘기고 생략하면 null 이다. 명시 통화 성공도 Vary 는 Accept-Language 그대로다 (#20 C2)")
    void listPassesCurrencyThrough() {
        given(productWebUseCase.searchProducts(any(), any(), any(), anyInt(), anyInt(), any())).willReturn(new SliceResponse<>(List.of(), false));

        MvcTestResult explicit = mvc.get().uri("/api/v1/products").param("currency", "USD").param("sortType", "PRICE_ASC").exchange();
        assertThat(mvc.get().uri("/api/v1/products").exchange()).hasStatusOk();

        assertThat(explicit).hasStatusOk();
        assertThat(explicit.getResponse().getHeader("Vary")).contains("Accept-Language");
        verify(productWebUseCase).searchProducts(null, null, ProductSortType.PRICE_ASC, 0, 20, "USD");
        verify(productWebUseCase).searchProducts(null, null, ProductSortType.NEWEST, 0, 20, null);
    }

    /**
     * #20 C1 명시 통화 성공 응답의 JSON 모양 — 그 통화로 팔지 않는 SKU 는 가격 키가 빠지지 않고 {@code null} 로 있고(FE 는 {@code MoneyItem | null}),
     * {@code soldInCurrency} 는 true · false 로 나간다. 컨트롤러는 {@code Cache-Control} 을 직접 싣지 않는다 — 있다면 Spring Security 기본 헤더다.
     */
    @Test
    @DisplayName("명시 통화 응답 — 미지원 SKU 의 salePrice · additionalPrice 는 null 키로 있고 soldInCurrency 는 true · false 다")
    void detailExplicitCurrencyJsonShape() {
        CodeNameDescriptionMetadata onSale = CodeNameDescriptionMetadata.of("ON_SALE", "판매중", "구매할 수 있습니다.");
        given(productWebUseCase.getProduct(7301L, "USD")).willReturn(ProductDetailResponse.builder()
            .productId("7301").name("저고리").categoryPath(List.of()).images(List.of())
            .salePrice(MoneyItem.of(1_237, "USD")).saleStatus(onSale).optionGroups(List.of())
            .skus(List.of(
                ProductSkuItem.builder().skuId("10").optionValueIds(List.of())
                    .additionalPrice(MoneyItem.of(0, "USD")).salePrice(MoneyItem.of(1_237, "USD")).saleStatus(onSale).soldInCurrency(true).build(),
                ProductSkuItem.builder().skuId("11").optionValueIds(List.of())
                    .additionalPrice(null).salePrice(null).saleStatus(onSale).soldInCurrency(false).build()))
            .build());

        MvcTestResult result = mvc.get().uri("/api/v1/products/7301").param("currency", "USD").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.skus[0]").asMap()
            .containsOnlyKeys("skuId", "optionValueIds", "additionalPrice", "salePrice", "saleStatus", "soldInCurrency");
        assertThat(result).bodyJson().extractingPath("$.dataBody.skus[0].soldInCurrency").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath("$.dataBody.skus[0].salePrice").isEqualTo(Map.of("amount", 1_237, "currency", "USD"));
        assertThat(result).bodyJson().extractingPath("$.dataBody.skus[1]").asMap()
            .containsOnlyKeys("skuId", "optionValueIds", "additionalPrice", "salePrice", "saleStatus", "soldInCurrency")
            .containsEntry("salePrice", null).containsEntry("additionalPrice", null).containsEntry("soldInCurrency", false);
        assertThat(result.getResponse().getHeader("Vary")).contains("Accept-Language");
        // 컨트롤러는 Cache-Control 을 싣지 않는다 — 아래는 Spring Security 기본 헤더(실제 ResourceServerSecurityConfigurer)라 공유 캐시가 저장하지 않는다
        assertThat(result.getResponse().getHeaders("Cache-Control")).containsExactly("no-cache, no-store, max-age=0, must-revalidate");
        assertThat(result.getResponse().getHeaders("Pragma")).containsExactly("no-cache");
    }

    /** 선택 통화 목록(';' 구분, 빈 문자열은 빈 목록)만 다른 실제 Facade. 통화 판정이 상품 조회보다 먼저라 나머지 포트는 부르지 않는다. */
    private static ProductWebFacade currencyFacade(ProductRepositoryPort products, String selectable) {
        List<CurrencyCode> currencies = selectable.isEmpty()
            ? List.of()
            : java.util.Arrays.stream(selectable.split(";")).map(CurrencyCode::valueOf).toList();
        var store = new StoreProperties(null, currencies);
        var skus = mock(SkuRepositoryPort.class);
        var images = mock(ProductImageRepositoryPort.class);
        return new ProductWebFacade(mock(CategoryProcessor.class), new ProductListProcessor(products, skus, images, store),
            new ProductDetailProcessor(products, mock(ProductOptionRepositoryPort.class), skus, mock(StockRepositoryPort.class), images,
                mock(ProductCustomOrderFieldRepositoryPort.class), store, mock(PriceSourceSnapshotRepositoryPort.class), new PriceSourceProperties(null),
                mock(com.commercefoundry.domainlayer.product.application.port.out.ProductContentBlockRepositoryPort.class)),
            new StoreCurrencyProcessor(store), new ProductWebPresenter());
    }

    @Test
    @DisplayName("상품 아이디가 숫자가 아니면 400 · PRODUCT_198 이다")
    void detailIdNotNumber() {
        assertBadRequest(mvc.get().uri("/api/v1/products/abc").exchange(), "PRODUCT_198", "productId");
        verifyNoInteractions(productWebUseCase);
    }

    private static void assertBadRequest(MvcTestResult result, String code, String field) {
        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage").asString().isNotBlank();
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].code").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].field").isEqualTo(field);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }
}
