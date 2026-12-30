package com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "상세 이미지 반영 작업의 대상과 결과. 알 수 없는 칸은 생략한다")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Cafe24DetailImageApplyJobResponse(

    @Schema(description = "작업 아이디", example = "4611686018427387906")
    String jobId,

    @Schema(description = "상품 아이디. 작업 상태와 무관하게 내려간다", example = "7301")
    String productId,

    @Schema(description = "승인한 가져오기 작업 아이디", example = "4611686018427387905")
    String transferJobId,

    @Schema(description = "반영하기로 고른 이미지 수", example = "2")
    Integer approvedImages,

    @Schema(description = "결과 구분 — REPLACED(본문에 반영됨) · NO_NEW_REPLACEMENT(새로 바뀐 이미지 없음) · UNKNOWN(확인할 수 없음). 성공한 작업에만 있다",
        example = "{\"code\": \"REPLACED\", \"name\": \"본문에 반영됨\", \"description\": \"고른 이미지 중 하나 이상을 상품 본문에서 바꿨습니다.\"}")
    CodeNameDescriptionMetadata outcome,

    @Schema(description = "마지막 실행이 본문에서 바꾼 이미지 수. 성공하지 않았거나 알 수 없으면 생략", example = "2")
    Long replacedImages
) {
}
