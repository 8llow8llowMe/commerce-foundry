package com.commercefoundry.domainlayer.product.application.info;

import java.time.Instant;

public final class RestockAlertInfo {

    /** 회원 자신의 신청 한 건. 회원 아이디는 토큰에서만 오고 응답에 싣지 않는다. */
    public record Subscription(long productId, long skuId, Instant subscribedAt) {
    }

    private RestockAlertInfo() {
    }
}
