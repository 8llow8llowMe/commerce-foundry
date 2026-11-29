package com.commercefoundry.domainlayer.product.application.model;

import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;

/**
 * 재주문 추천 목록의 상태 거르기 입력. 컨트롤러는 도메인 타입을 쓰지 않으므로(아키텍처 규칙 H1) 같은 값의 입력 타입을 둔다.
 * 값은 {@link StockReorderPolicy.Status} 와 이름이 같아야 한다.
 */
public enum ReorderSuggestionStatusFilter {
    REORDER_NOW,
    LEAD_TIME_MISSING,
    SUFFICIENT,
    NO_RECENT_SALES;

    public StockReorderPolicy.Status toStatus() {
        return StockReorderPolicy.Status.valueOf(name());
    }
}
