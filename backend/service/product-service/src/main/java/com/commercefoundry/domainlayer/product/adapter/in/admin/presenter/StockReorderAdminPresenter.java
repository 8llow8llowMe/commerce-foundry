package com.commercefoundry.domainlayer.product.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.SkuReorderSettingResponse;
import com.commercefoundry.domainlayer.product.application.info.StockReorderInfo;
import org.springframework.stereotype.Component;

@Component
public class StockReorderAdminPresenter {

    public SkuReorderSettingResponse toSettingResponse(StockReorderInfo.Setting setting) {
        return new SkuReorderSettingResponse(String.valueOf(setting.skuId()), setting.configured(), setting.leadTimeDays(), setting.incomingQuantity(),
            setting.incomingUpdatedAt(), setting.updatedAt());
    }
}
