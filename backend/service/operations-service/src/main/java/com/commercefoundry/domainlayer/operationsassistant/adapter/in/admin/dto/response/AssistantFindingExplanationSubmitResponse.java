package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "운영 비서 탐지 결과 설명 접수 결과")
public record AssistantFindingExplanationSubmitResponse(
    @Schema(description = "설명 아이디. 조회 API 경로에 쓴다", example = "9250000000000001")
    String explanationId,

    @Schema(description = "같은 요청 키 · 같은 종류로 진행 중인 설명을 돌려줬으면 true", example = "false")
    boolean replayed,

    @Schema(description = "설명할 탐지 종류")
    CodeNameDescriptionMetadata type
) {
}
