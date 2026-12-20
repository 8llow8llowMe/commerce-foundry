package com.commercefoundry.domainlayer.display.application.service;

import com.commercefoundry.domainlayer.display.adapter.in.web.dto.response.DisplayMainResponse;
import com.commercefoundry.domainlayer.display.adapter.in.web.presenter.DisplayWebPresenter;
import com.commercefoundry.domainlayer.display.application.port.in.DisplayWebUseCase;
import com.commercefoundry.domainlayer.display.application.service.processor.DisplaySectionProcessor;
import com.commercefoundry.domainlayer.display.domain.model.DisplaySectionContent;
import com.commercefoundry.domainlayer.look.application.service.processor.LookWebProcessor;
import com.commercefoundry.domainlayer.look.domain.model.LookContent;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductListProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.StoreCurrencyProcessor;
import com.commercefoundry.domainlayer.product.domain.model.ProductSummary;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 고객 메인 전시. 모든 섹션과 참조 룩의 상품 아이디를 모아 {@link ProductListProcessor#summarizeVisible} 로 한 번에 읽는다.
 * 섹션 · 룩과 카드의 상품 행 · SKU 집계 · 이미지가 같은 시점의 데이터를 보도록 읽기 전용 REPEATABLE_READ 로 조회한다.
 */
@Service
@RequiredArgsConstructor
public class DisplayWebFacade implements DisplayWebUseCase {

    private final DisplaySectionProcessor displaySectionProcessor;
    private final ProductListProcessor productListProcessor;
    private final DisplayWebPresenter displayWebPresenter;
    private final LookWebProcessor lookWebProcessor;
    private final StoreCurrencyProcessor storeCurrencyProcessor;

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DisplayMainResponse getMain(String currency) {
        CurrencyCode requestedCurrency = storeCurrencyProcessor.select(currency).orElse(null);
        Locale locale = LocaleContextHolder.getLocale();
        List<DisplaySectionContent> contents = displaySectionProcessor.getLiveContents();
        Map<Long, LookContent> looks = lookWebProcessor.getVisibleContentsByIds(displaySectionProcessor.lookIdsOf(contents));
        var productIds = displaySectionProcessor.productIdsOf(contents.stream().filter(content -> !content.isLegacyLook()).toList());
        productIds.addAll(LookContent.productIdsOf(looks.values()));
        Map<Long, ProductSummary> visibleProducts = productListProcessor.summarizeVisible(productIds, locale, requestedCurrency);
        return displayWebPresenter.toMainResponse(displaySectionProcessor.toMainInfo(contents, visibleProducts, looks), locale);
    }
}
