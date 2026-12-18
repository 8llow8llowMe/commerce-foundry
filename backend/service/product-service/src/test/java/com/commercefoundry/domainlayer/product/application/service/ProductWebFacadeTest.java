package com.commercefoundry.domainlayer.product.application.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.category.application.service.processor.CategoryProcessor;
import com.commercefoundry.domainlayer.category.domain.model.Category;
import com.commercefoundry.domainlayer.product.adapter.in.web.presenter.ProductWebPresenter;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.info.ProductDetailInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductListItemInfo;
import com.commercefoundry.domainlayer.product.application.model.ProductSearchCriteria;
import com.commercefoundry.domainlayer.product.application.model.ProductSortType;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductListProcessor;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.support.ProductFixtures;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.SliceImpl;
import org.springframework.context.i18n.LocaleContextHolder;

@ExtendWith(MockitoExtension.class)
class ProductWebFacadeTest {

    // 숨김 규칙 자체는 CategoryProcessorTest 가 본다. 여기서는 Facade 가 용도별 메서드의 결과를 그대로 넘기는지만 본다
    private static final List<Category> VISIBLE_PATH = List.of(new Category(1, null, "상의", 0, true), new Category(11, 1L, "저고리", 0, true));
    private static final Slice<ProductListItemInfo> EMPTY = new SliceImpl<>(List.of(), PageRequest.of(0, 20), false);

    @Mock
    private CategoryProcessor categoryProcessor;

    @Mock
    private ProductListProcessor productListProcessor;

    @Mock
    private ProductDetailProcessor productDetailProcessor;

    @Mock
    private ProductWebPresenter productWebPresenter;

    private ProductWebFacade facade;

    @BeforeEach
    void setUp() {
        // 통화 판정은 실제 Processor — 선택 통화 KRW · USD (판정 자체는 StoreCurrencyProcessorTest 가 본다)
        var storeCurrencyProcessor = new com.commercefoundry.domainlayer.product.application.service.processor.StoreCurrencyProcessor(
            new com.commercefoundry.global.properties.StoreProperties(null,
                List.of(com.commercefoundry.shared.commerce.CurrencyCode.KRW, com.commercefoundry.shared.commerce.CurrencyCode.USD)));
        facade = new ProductWebFacade(categoryProcessor, productListProcessor, productDetailProcessor, storeCurrencyProcessor, productWebPresenter);
    }

    @Test
    @DisplayName("카테고리 조건이 없으면 카테고리를 읽지 않고 전체로 찾는다")
    void searchWithoutCategory() {
        given(productListProcessor.search(any(), any(), isNull())).willReturn(EMPTY);

        facade.searchProducts(null, null, ProductSortType.PRICE_ASC, 2, 30);

        verify(productListProcessor).search(new ProductSearchCriteria(null, null, ProductSortType.PRICE_ASC, 2, 30), LocaleContextHolder.getLocale(), null);
        verifyNoInteractions(categoryProcessor);
        verify(productWebPresenter).toListResponse(EMPTY, LocaleContextHolder.getLocale());
    }

    @Test
    @DisplayName("카테고리 조건은 CategoryProcessor.subtreeIdsOf 의 하위 집합(숨김 무관)으로 펼친다")
    void searchExpandsSubtreeIncludingHidden() {
        given(categoryProcessor.subtreeIdsOf(11L)).willReturn(Set.of(11L, 111L, 1111L));
        given(productListProcessor.search(any(), any(), isNull())).willReturn(EMPTY);

        facade.searchProducts(null, 11L, ProductSortType.NEWEST, 0, 20);

        verify(productListProcessor).search(new ProductSearchCriteria(null, Set.of(11L, 111L, 1111L), ProductSortType.NEWEST, 0, 20),
            LocaleContextHolder.getLocale(), null);
    }

    @Test
    @DisplayName("없는 카테고리면 빈 집합으로 넘긴다 — 어댑터가 쿼리 없이 빈 목록을 준다")
    void searchWithUnknownCategory() {
        given(categoryProcessor.subtreeIdsOf(999L)).willReturn(Set.of());
        given(productListProcessor.search(any(), any(), isNull())).willReturn(EMPTY);

        facade.searchProducts(null, 999L, ProductSortType.NEWEST, 0, 20);

        verify(productListProcessor).search(new ProductSearchCriteria(null, Set.of(), ProductSortType.NEWEST, 0, 20), LocaleContextHolder.getLocale(), null);
    }

    @Test
    @DisplayName("검색어는 앞뒤 공백을 뺀 채 카테고리 조건과 함께 조회 조건에 담는다")
    void searchWithKeyword() {
        given(categoryProcessor.subtreeIdsOf(11L)).willReturn(Set.of(11L));
        given(productListProcessor.search(any(), any(), isNull())).willReturn(EMPTY);

        facade.searchProducts("  저고리 ", 11L, ProductSortType.NEWEST, 0, 20);

        verify(productListProcessor).search(new ProductSearchCriteria("저고리", Set.of(11L), ProductSortType.NEWEST, 0, 20), LocaleContextHolder.getLocale(), null);
    }

    @Test
    @DisplayName("목록 명시 통화(#20 C2)는 카테고리 · 상품을 읽기 전에 판정한다 — 고를 수 없으면 아무 Processor 도 부르지 않고, 고르면 통화 오버로드로 넘긴다")
    void searchSelectsCurrencyBeforeAnyRead() {
        assertThatThrownBy(() -> facade.searchProducts(null, 11L, ProductSortType.NEWEST, 0, 20, "usd"))
            .isInstanceOf(ProductException.class)
            .extracting(error -> ((ProductException) error).getErrorCode())
            .isEqualTo(ProductErrorCode.CURRENCY_UNSUPPORTED);
        verifyNoInteractions(categoryProcessor, productListProcessor, productWebPresenter);

        given(categoryProcessor.subtreeIdsOf(11L)).willReturn(Set.of(11L));
        given(productListProcessor.search(any(), any(), any())).willReturn(EMPTY);

        facade.searchProducts(" 저고리 ", 11L, ProductSortType.PRICE_DESC, 1, 30, "USD");

        ProductSearchCriteria criteria = new ProductSearchCriteria("저고리", Set.of(11L), ProductSortType.PRICE_DESC, 1, 30);
        verify(productListProcessor).search(criteria, LocaleContextHolder.getLocale(), com.commercefoundry.shared.commerce.CurrencyCode.USD);
        verify(productListProcessor, org.mockito.Mockito.never()).search(any(), any());
        verify(productWebPresenter).toListResponse(EMPTY, LocaleContextHolder.getLocale());
    }

    @Test
    @DisplayName("목록 통화 미지정은 null 그대로 같은 Processor 메서드에 넘긴다 — 기존 질의로 가는 판단은 Processor 가 한다(ProductListProcessorTest)")
    void searchWithoutCurrencyKeepsTheExistingPath() {
        given(productListProcessor.search(any(), any(), isNull())).willReturn(EMPTY);

        facade.searchProducts(null, null, ProductSortType.NEWEST, 0, 20, null);

        verify(productListProcessor).search(new ProductSearchCriteria(null, null, ProductSortType.NEWEST, 0, 20), LocaleContextHolder.getLocale(), null);
        verify(productListProcessor, org.mockito.Mockito.never()).search(any(), any());
        verify(productWebPresenter).toListResponse(EMPTY, LocaleContextHolder.getLocale());
    }

    @Test
    @DisplayName("상세는 상품을 먼저 읽고, 대표 카테고리의 보이는 경로(CategoryProcessor.visiblePathOf)를 넘긴다")
    void detailPassesVisiblePath() {
        Product product = ProductFixtures.product(7L, 1111L);
        ProductDetailInfo detail = mock(ProductDetailInfo.class);
        given(productDetailProcessor.getVisibleProduct(7L)).willReturn(product);
        given(categoryProcessor.visiblePathOf(1111L)).willReturn(VISIBLE_PATH);
        given(productDetailProcessor.getDetail(any(), any(), any(), isNull())).willReturn(detail);

        facade.getProduct(7L);

        InOrder order = inOrder(productDetailProcessor, categoryProcessor);
        order.verify(productDetailProcessor).getVisibleProduct(7L);
        order.verify(categoryProcessor).visiblePathOf(1111L);
        order.verify(productDetailProcessor).getDetail(product, VISIBLE_PATH, LocaleContextHolder.getLocale(), null);
        verify(productWebPresenter).toDetailResponse(detail, LocaleContextHolder.getLocale());
    }

    @Test
    @DisplayName("명시 통화(#20 C1)는 상품을 읽기 전에 판정하고, 고른 통화를 상세 Processor 에 넘긴다. 고를 수 없으면 상품을 읽지 않는다")
    void detailSelectsCurrencyBeforeReadingTheProduct() {
        Product product = ProductFixtures.product(7L, 1111L);
        ProductDetailInfo detail = mock(ProductDetailInfo.class);
        given(productDetailProcessor.getVisibleProduct(7L)).willReturn(product);
        given(categoryProcessor.visiblePathOf(1111L)).willReturn(VISIBLE_PATH);
        given(productDetailProcessor.getDetail(any(), any(), any(), any())).willReturn(detail);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> facade.getProduct(7L, "usd"))
            .isInstanceOf(com.commercefoundry.domainlayer.product.application.exception.ProductException.class)
            .extracting(error -> ((com.commercefoundry.domainlayer.product.application.exception.ProductException) error).getErrorCode())
            .isEqualTo(com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode.CURRENCY_UNSUPPORTED);
        org.mockito.Mockito.verify(productDetailProcessor, org.mockito.Mockito.never()).getVisibleProduct(7L);

        facade.getProduct(7L, "USD");

        InOrder order = inOrder(productDetailProcessor);
        order.verify(productDetailProcessor).getVisibleProduct(7L);
        order.verify(productDetailProcessor).getDetail(product, VISIBLE_PATH, LocaleContextHolder.getLocale(), com.commercefoundry.shared.commerce.CurrencyCode.USD);
    }

    @Test
    @DisplayName("Accept-Language en은 문구 Processor와 metadata Presenter에 같은 로케일을 전달한다")
    void englishLocalePassesToProcessorsAndPresenter() {
        var previous = LocaleContextHolder.getLocaleContext();
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        try {
            Product product = ProductFixtures.product(7L, 1111L);
            ProductDetailInfo detail = mock(ProductDetailInfo.class);
            given(productListProcessor.search(any(), any(), isNull())).willReturn(EMPTY);
            given(productDetailProcessor.getVisibleProduct(7L)).willReturn(product);
            given(categoryProcessor.visiblePathOf(1111L)).willReturn(VISIBLE_PATH);
            given(productDetailProcessor.getDetail(product, VISIBLE_PATH, Locale.ENGLISH, null)).willReturn(detail);

            facade.searchProducts(null, null, ProductSortType.NEWEST, 0, 20);
            facade.getProduct(7L);

            verify(productListProcessor).search(any(), org.mockito.ArgumentMatchers.eq(Locale.ENGLISH), isNull());
            verify(productDetailProcessor).getDetail(product, VISIBLE_PATH, Locale.ENGLISH, null);
            verify(productWebPresenter).toListResponse(EMPTY, Locale.ENGLISH);
            verify(productWebPresenter).toDetailResponse(detail, Locale.ENGLISH);
        } finally {
            LocaleContextHolder.setLocaleContext(previous);
        }
    }

    @Test
    void capturesLocaleOnceBeforeCallingTheProcessor() {
        var previous = LocaleContextHolder.getLocaleContext();
        LocaleContextHolder.setLocale(Locale.UK);
        try {
            given(productListProcessor.search(any(), org.mockito.ArgumentMatchers.eq(Locale.UK), isNull())).willAnswer(invocation -> {
                LocaleContextHolder.setLocale(Locale.KOREAN);
                return EMPTY;
            });
            facade.searchProducts(null, null, ProductSortType.NEWEST, 0, 20);
            verify(productWebPresenter).toListResponse(EMPTY, Locale.UK);
        } finally {
            LocaleContextHolder.setLocaleContext(previous);
        }
    }

    @Test
    @DisplayName("없거나 숨긴 상품이면 카테고리를 읽지 않고 PRODUCT_001 이다")
    void detailNotFound() {
        given(productDetailProcessor.getVisibleProduct(7L)).willThrow(new ProductException(ProductErrorCode.NOT_FOUND_PRODUCT));

        assertThatThrownBy(() -> facade.getProduct(7L)).isInstanceOf(ProductException.class);
        verifyNoInteractions(categoryProcessor, productWebPresenter);
    }
}
