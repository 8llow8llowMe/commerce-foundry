package com.commercefoundry.domainlayer.product.application.port.in;

import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.RestockAlertListResponse;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.RestockAlertResponse;

/** 고객 재입고 알림 신청(#229 ③). 회원 아이디는 토큰에서만 받는다. */
public interface RestockAlertWebUseCase {

    RestockAlertResponse subscribe(long memberId, long productId, long skuId);

    void cancel(long memberId, long productId, long skuId);

    RestockAlertListResponse getSubscriptions(long memberId, long productId);
}
