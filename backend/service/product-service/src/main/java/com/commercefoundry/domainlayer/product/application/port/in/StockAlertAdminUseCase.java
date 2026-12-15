package com.commercefoundry.domainlayer.product.application.port.in;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.item.StockAlertAdminItem;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.StockAlertPolicyResponse;
import com.commercefoundry.persistence.dto.PageResponse;

public interface StockAlertAdminUseCase {

    StockAlertPolicyResponse getPolicy(long skuId);

    /** velocityThresholdEnabled 가 null 이면 기존 판매 속도 opt-in 값을 유지한다(신규는 꺼짐). */
    StockAlertPolicyResponse setPolicy(long skuId, long thresholdQuantity, Boolean velocityThresholdEnabled, long actorMemberId);

    void clearPolicy(long skuId, long actorMemberId);

    PageResponse<StockAlertAdminItem> getLowStocks(int page, int size);
}
