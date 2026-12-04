package com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

public record StockReorderExplanationResponse(
    @Schema(description = "설명 작업 아이디. 작업 조회와 완료 알림에 사용합니다.", example = "4611686018427387905")
    String jobId
) {
}
