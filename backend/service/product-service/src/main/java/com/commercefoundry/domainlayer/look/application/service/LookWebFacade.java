package com.commercefoundry.domainlayer.look.application.service;

import com.commercefoundry.domainlayer.look.adapter.in.web.dto.response.LookDetailResponse;
import com.commercefoundry.domainlayer.look.adapter.in.web.dto.response.LookSummaryResponse;
import com.commercefoundry.domainlayer.look.adapter.in.web.dto.response.ProductLookListResponse;
import com.commercefoundry.domainlayer.look.adapter.in.web.presenter.LookWebPresenter;
import com.commercefoundry.domainlayer.look.application.port.in.LookWebUseCase;
import com.commercefoundry.domainlayer.look.application.service.processor.LookWebProcessor;
import com.commercefoundry.domainlayer.look.domain.model.LookContent;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductListProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.StoreCurrencyProcessor;
import com.commercefoundry.domainlayer.product.domain.model.ProductSummary;
import com.commercefoundry.persistence.dto.SliceResponse;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 고객 룩 조회. 쿼리는 룩 1 + 아이템 1(룩 아이디 in 절) + 상품 카드 4(모든 룩의 상품 아이디를 합쳐 한 번 — 상품 행 · SKU 집계 · 대표 이미지 · 정지 이미지)다.
 * 상품 카드는 {@link ProductListProcessor#summarizeVisible} 로 받아 상품 목록과 같은 값을 낸다. 상품별 룩은 룩 노출 판정 전에 기준 상품을 확인한다.
 * 기준 상품 · 룩과 카드의 상품 행 · SKU 집계 · 이미지가 같은 시점의 데이터를 보도록 읽기 전용 REPEATABLE_READ 로 조회한다.
 */
@Service
@RequiredArgsConstructor
public class LookWebFacade implements LookWebUseCase {

    private final LookWebProcessor lookWebProcessor;
    private final ProductListProcessor productListProcessor;
    private final ProductDetailProcessor productDetailProcessor;
    private final LookWebPresenter lookWebPresenter;
    private final StoreCurrencyProcessor storeCurrencyProcessor;

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SliceResponse<LookSummaryResponse> getLooks(int page, int size, String currency) {
        CurrencyCode requestedCurrency = storeCurrencyProcessor.select(currency).orElse(null);
        Locale locale = LocaleContextHolder.getLocale();
        Slice<LookContent> slice = lookWebProcessor.getVisibleSlice(page, size);
        Map<Long, ProductSummary> visibleProducts = productListProcessor.summarizeVisible(LookContent.productIdsOf(slice.getContent()), locale, requestedCurrency);
        return lookWebPresenter.toSliceResponse(slice.map(content -> lookWebProcessor.toInfo(content, visibleProducts)), locale);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public LookDetailResponse getLook(long lookId, String currency) {
        CurrencyCode requestedCurrency = storeCurrencyProcessor.select(currency).orElse(null);
        Locale locale = LocaleContextHolder.getLocale();
        LookContent content = lookWebProcessor.getVisibleContent(lookId);
        Map<Long, ProductSummary> visibleProducts = productListProcessor.summarizeVisible(content.productIds(), locale, requestedCurrency);
        return lookWebPresenter.toDetailResponse(lookWebProcessor.toInfo(content, visibleProducts), locale);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ProductLookListResponse getLooksOfProduct(long productId, String currency) {
        CurrencyCode requestedCurrency = storeCurrencyProcessor.select(currency).orElse(null);
        Locale locale = LocaleContextHolder.getLocale();
        productDetailProcessor.requireVisibleProduct(productId, requestedCurrency);
        List<LookContent> contents = lookWebProcessor.getVisibleContentsOfProduct(productId);
        Map<Long, ProductSummary> visibleProducts = productListProcessor.summarizeVisible(LookContent.productIdsOf(contents), locale, requestedCurrency);
        return lookWebPresenter.toProductLookListResponse(lookWebProcessor.toInfos(contents, visibleProducts), locale);
    }
}
