package com.commercefoundry.domainlayer.product.application.service;

import com.commercefoundry.domainlayer.category.application.service.processor.CategoryProcessor;
import com.commercefoundry.domainlayer.category.domain.model.Category;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.ProductDetailResponse;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.ProductListItemResponse;
import com.commercefoundry.domainlayer.product.adapter.in.web.presenter.ProductWebPresenter;
import com.commercefoundry.domainlayer.product.application.info.ProductListItemInfo;
import com.commercefoundry.domainlayer.product.application.model.ProductSearchCriteria;
import com.commercefoundry.domainlayer.product.application.model.ProductSortType;
import com.commercefoundry.domainlayer.product.application.port.in.ProductWebUseCase;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductListProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.StoreCurrencyProcessor;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.persistence.dto.SliceResponse;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Slice;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 고객 상품 조회. 카테고리는 카테고리 컨텍스트의 {@link CategoryProcessor} 용도별 메서드로만 받는다 — 숨김 규칙은 그 컨텍스트가 정하고,
 * 그 컨텍스트의 포트 · 어댑터를 직접 주입하지 않는다 ({@code architecture-guide.md} §3 컨텍스트 간 의존 규칙).
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ProductWebFacade implements ProductWebUseCase {

    private final CategoryProcessor categoryProcessor;
    private final ProductListProcessor productListProcessor;
    private final ProductDetailProcessor productDetailProcessor;
    private final StoreCurrencyProcessor storeCurrencyProcessor;
    private final ProductWebPresenter productWebPresenter;

    /**
     * 카테고리 조건은 하위 카테고리까지 펼친다 — 숨김 여부와 무관하다(숨김은 메뉴에서만 뺀다). 없는 아이디는 빈 집합이라 어댑터가 쿼리 없이 빈 목록을 준다.
     */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SliceResponse<ProductListItemResponse> searchProducts(String keyword, Long categoryId, ProductSortType sortType, int page, int size) {
        return searchProducts(keyword, categoryId, sortType, page, size, null);
    }

    /**
     * 통화 판정이 카테고리 · 상품 조회보다 먼저다 — 고를 수 없는 통화는 400 {@code PRODUCT_009} 이고 아무것도 읽지 않는다(#20 C2).
     * 통화는 고른 값(미지정이면 null) 그대로 {@link ProductListProcessor} 에 넘긴다 — null 이면 기존 질의를 타는 판단은 Processor 가 한다.
     *
     * <p>REPEATABLE_READ 는 상품 행 · SKU 집계 · 대표 이미지 · 정지 이미지 4 질의가 한 시점을 보게 하려는 것이다 — 사이에 커밋된 가격 · SKU 수정이 카드 한 장에
     * 섞이지 않는다({@link #getProduct(long, String)} 와 같은 격리). 읽기 전용이라 질의 · 응답은 같다.
     */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SliceResponse<ProductListItemResponse> searchProducts(String keyword, Long categoryId, ProductSortType sortType, int page, int size, String currency) {
        CurrencyCode requestedCurrency = storeCurrencyProcessor.select(currency).orElse(null);
        Locale locale = LocaleContextHolder.getLocale();
        Set<Long> categoryIds = categoryId == null ? null : categoryProcessor.subtreeIdsOf(categoryId);
        ProductSearchCriteria criteria = new ProductSearchCriteria(keyword, categoryIds, sortType, page, size);
        Slice<ProductListItemInfo> items = productListProcessor.search(criteria, locale, requestedCurrency);
        return productWebPresenter.toListResponse(items, locale);
    }

    /**
     * 상품을 먼저 읽는다 — 없거나 숨긴 상품이면 카테고리를 읽지 않고 404 다.
     *
     * <p>REPEATABLE_READ 는 PRICE_BOOK 모드의 가격 원천 snapshot 이 이 TX 에 참여해 상품 · SKU · 가격행 · 재고를 한 시점 · 커넥션 하나로 읽게 하려는 것이다(#20 D3).
     * 그러지 않으면 읽기 사이에 커밋된 가격 수정이 가짜 drift(500)로 보인다. LEGACY 도 같은 격리로 읽는다 — 읽기 전용이라 응답은 같다.
     */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ProductDetailResponse getProduct(long productId) {
        return getProduct(productId, null);
    }

    /**
     * 통화 검증이 상품 조회보다 먼저다 — 고를 수 없는 통화는 상품 존재와 무관하게 400 {@code PRODUCT_009} 다.
     * 기준통화와 다른 명시 통화(#20 C1)의 가격 snapshot 도 이 TX(read-only · REPEATABLE_READ)에 참여해 앞의 읽기와 한 시점이다.
     */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ProductDetailResponse getProduct(long productId, String currency) {
        CurrencyCode requestedCurrency = storeCurrencyProcessor.select(currency).orElse(null);
        Locale locale = LocaleContextHolder.getLocale();
        Product product = productDetailProcessor.getVisibleProduct(productId);
        List<Category> categoryPath = categoryProcessor.visiblePathOf(product.categoryId());
        return productWebPresenter.toDetailResponse(productDetailProcessor.getDetail(product, categoryPath, locale, requestedCurrency), locale);
    }
}
