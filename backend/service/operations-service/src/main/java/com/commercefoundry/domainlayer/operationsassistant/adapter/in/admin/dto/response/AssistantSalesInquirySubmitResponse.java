package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "운영 비서 매출 문장 문의 접수 결과")
public record AssistantSalesInquirySubmitResponse(
    @Schema(description = "문의 아이디. 조회 API 경로에 쓴다", example = "9250000000000001")
    String inquiryId,

    @Schema(description = "같은 요청 키 · 같은 문장으로 진행 중인 문의를 돌려줬으면 true", example = "false")
    boolean replayed
) {
}
