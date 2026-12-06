package com.commercefoundry.domainlayer.product.application.port.in;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ReorderSuggestionListResponse;
import com.commercefoundry.domainlayer.product.application.model.ReorderSuggestionStatusFilter;

public interface StockReorderSuggestionAdminUseCase {

    /** 저장된 추천 스냅숏 목록. status 가 null 이면 전체. 집계를 다시 돌리지 않는다. */
    ReorderSuggestionListResponse getSuggestions(ReorderSuggestionStatusFilter status, int page, int size, long requestedByMemberId);
}
