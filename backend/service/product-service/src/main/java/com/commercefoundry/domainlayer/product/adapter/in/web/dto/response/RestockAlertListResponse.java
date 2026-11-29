package com.commercefoundry.domainlayer.product.adapter.in.web.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(description = "이 상품에서 내가 신청한 재입고 알림 (SKU 아이디 순). 없으면 빈 배열")
public record RestockAlertListResponse(

    @Schema(description = "신청 목록")
    List<RestockAlertResponse> subscriptions
) {
}
