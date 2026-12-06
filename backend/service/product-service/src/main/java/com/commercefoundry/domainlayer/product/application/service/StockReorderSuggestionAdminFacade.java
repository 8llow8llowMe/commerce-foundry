package com.commercefoundry.domainlayer.product.application.service;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ReorderSuggestionListResponse;
import com.commercefoundry.domainlayer.product.adapter.in.admin.presenter.StockReorderAdminPresenter;
import com.commercefoundry.domainlayer.product.application.model.ReorderSuggestionStatusFilter;
import com.commercefoundry.domainlayer.product.application.port.in.StockReorderSuggestionAdminUseCase;
import com.commercefoundry.domainlayer.product.application.service.processor.StockReorderExplanationListProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.StockReorderSuggestionProcessor;
import java.time.Instant;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class StockReorderSuggestionAdminFacade implements StockReorderSuggestionAdminUseCase {

    private final StockReorderSuggestionProcessor processor;
    private final StockReorderExplanationListProcessor explanations;
    private final StockReorderAdminPresenter presenter;

    /** 추천 조회 트랜잭션을 닫고 나서 Operations에 한 번 조회한다. */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ReorderSuggestionListResponse getSuggestions(ReorderSuggestionStatusFilter status, int page, int size, long requestedByMemberId) {
        var list = processor.getSuggestions(status == null ? null : status.toStatus(), page, size);
        var visible = explanations.findVisible(list, requestedByMemberId);
        if (!visible.isEmpty() && !canAttach(list.calculatedAt())) {
            visible = Map.of();
        }
        return presenter.toSuggestionListResponse(list, visible);
    }

    private boolean canAttach(Instant calculatedAt) {
        try {
            return processor.isFreshGeneration(calculatedAt);
        } catch (DataAccessException | TransactionException unavailable) {
            // 기존 목록은 이미 읽었다. 재확인에 실패하면 설명만 생략한다.
            return false;
        }
    }
}
