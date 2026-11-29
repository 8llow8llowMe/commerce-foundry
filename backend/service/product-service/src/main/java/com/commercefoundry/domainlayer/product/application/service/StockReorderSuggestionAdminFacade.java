package com.commercefoundry.domainlayer.product.application.service;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ReorderSuggestionListResponse;
import com.commercefoundry.domainlayer.product.adapter.in.admin.presenter.StockReorderAdminPresenter;
import com.commercefoundry.domainlayer.product.application.model.ReorderSuggestionStatusFilter;
import com.commercefoundry.domainlayer.product.application.port.in.StockReorderSuggestionAdminUseCase;
import com.commercefoundry.domainlayer.product.application.service.processor.StockReorderSuggestionProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class StockReorderSuggestionAdminFacade implements StockReorderSuggestionAdminUseCase {

    private final StockReorderSuggestionProcessor processor;
    private final StockReorderAdminPresenter presenter;

    /** 상태 행 · 목록 · count 를 같은 스냅숏으로 읽어, 재계산과 겹쳐도 계산 시각과 행이 어긋나지 않게 한다. */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ReorderSuggestionListResponse getSuggestions(ReorderSuggestionStatusFilter status, int page, int size) {
        return presenter.toSuggestionListResponse(processor.getSuggestions(status == null ? null : status.toStatus(), page, size));
    }
}
