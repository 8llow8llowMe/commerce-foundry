package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;

@Schema(description = "운영 비서 순매출 질문 접수 결과")
public record AssistantSalesQuestionSubmitResponse(
    @Schema(description = "질문 작업 아이디. 조회 API 경로에 쓴다", example = "9250000000000001")
    String questionId,

    @Schema(description = "같은 요청 키 · 같은 입력으로 진행 중인 질문을 돌려줬으면 true", example = "false")
    boolean replayed,

    @Schema(description = "기간 단위")
    CodeNameDescriptionMetadata periodType,

    @Schema(description = "시작일 (포함)", example = "2026-11-30")
    LocalDate startDate,

    @Schema(description = "종료일 (포함)", example = "2026-11-30")
    LocalDate endDate,

    @Schema(description = "기간을 정한 매장 시간대", example = "Asia/Seoul")
    String zone,

    @Schema(description = "질문 통화", example = "KRW")
    String currency
) {
}
