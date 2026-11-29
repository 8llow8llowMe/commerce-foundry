package com.commercefoundry.domainlayer.product.application.port.in;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.SkuReorderSettingResponse;

public interface StockReorderAdminUseCase {

    SkuReorderSettingResponse getSetting(long skuId);

    SkuReorderSettingResponse setSetting(long skuId, Integer leadTimeDays, Long incomingQuantity, long actorMemberId);

    void clearSetting(long skuId, long actorMemberId);
}
