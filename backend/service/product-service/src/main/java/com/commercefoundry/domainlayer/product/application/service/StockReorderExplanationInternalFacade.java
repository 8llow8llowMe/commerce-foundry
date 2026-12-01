package com.commercefoundry.domainlayer.product.application.service;

import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.StockReorderExplanationInputResponse;
import com.commercefoundry.domainlayer.product.adapter.in.internal.presenter.StockReorderExplanationInternalPresenter;
import com.commercefoundry.domainlayer.product.application.port.in.StockReorderExplanationInternalUseCase;
import com.commercefoundry.domainlayer.product.application.service.processor.StockReorderSuggestionProcessor;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class StockReorderExplanationInternalFacade implements StockReorderExplanationInternalUseCase {

    private final StockReorderSuggestionProcessor processor;
    private final StockReorderExplanationInternalPresenter presenter;

    /** 재계산이 겹쳐도 상태 행의 계산 시각과 추천 수치가 같은 스냅숏에 속하도록 함께 읽는다. */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public StockReorderExplanationInputResponse getExplanationInput(long skuId, Instant calculatedAt) {
        return presenter.toResponse(processor.getExplanationInput(skuId, calculatedAt));
    }
}
