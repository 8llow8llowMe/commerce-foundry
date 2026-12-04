package com.commercefoundry.domainlayer.product.application.service;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.StockReorderExplanationResponse;
import com.commercefoundry.domainlayer.product.adapter.in.admin.presenter.StockReorderExplanationAdminPresenter;
import com.commercefoundry.domainlayer.product.application.port.in.StockReorderExplanationAdminUseCase;
import com.commercefoundry.domainlayer.product.application.service.processor.StockReorderAuditProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.StockReorderExplanationRequestProcessor;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class StockReorderExplanationAdminFacade implements StockReorderExplanationAdminUseCase {

    private final StockReorderExplanationRequestProcessor requests;
    private final StockReorderExplanationAdminPresenter presenter;
    private final StockReorderAuditProcessor audit;

    // 등록을 소유한 operations 호출에 product DB 트랜잭션을 걸지 않는다.
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public StockReorderExplanationResponse request(long skuId, Instant calculatedAt, long requestedByMemberId) {
        boolean accepted = false;
        try {
            var response = presenter.toResponse(requests.register(skuId, calculatedAt, requestedByMemberId));
            accepted = true;
            return response;
        } finally {
            audit.explanationRequested(requestedByMemberId, skuId, accepted);
        }
    }
}
