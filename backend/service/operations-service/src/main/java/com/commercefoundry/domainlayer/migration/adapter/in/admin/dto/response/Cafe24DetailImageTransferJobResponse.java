package com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "상세 이미지 가져오기 작업의 대상")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Cafe24DetailImageTransferJobResponse(

    @Schema(description = "작업 아이디", example = "4611686018427387905")
    String jobId,

    @Schema(description = "상품 아이디. 작업 상태와 무관하게 내려가고, 저장된 값을 읽지 못하면 생략", example = "7301")
    String productId
) {
}
