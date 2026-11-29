package com.commercefoundry.domainlayer.product.adapter.in.web.presenter;

import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.RestockAlertListResponse;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.RestockAlertResponse;
import com.commercefoundry.domainlayer.product.application.info.RestockAlertInfo;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class RestockAlertWebPresenter {

    public RestockAlertResponse toResponse(RestockAlertInfo.Subscription subscription) {
        return new RestockAlertResponse(String.valueOf(subscription.productId()), String.valueOf(subscription.skuId()), subscription.subscribedAt());
    }

    public RestockAlertListResponse toListResponse(List<RestockAlertInfo.Subscription> subscriptions) {
        return new RestockAlertListResponse(subscriptions.stream().map(this::toResponse).toList());
    }
}
