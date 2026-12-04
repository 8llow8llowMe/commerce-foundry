package com.commercefoundry.domainlayer.product.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.StockReorderExplanationResponse;
import org.springframework.stereotype.Component;

@Component
public class StockReorderExplanationAdminPresenter {

    public StockReorderExplanationResponse toResponse(long jobId) {
        return new StockReorderExplanationResponse(Long.toString(jobId));
    }
}
