package com.commercefoundry.domainlayer.product.adapter.in.admin.dto.item;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;

@Builder
@Schema(description = "어드민 콘텐츠 블록 착용 정보 (FIT 블록)")
public record ProductContentBlockFitAdminItem(

    @Schema(description = "모델 키(cm)", example = "165")
    int modelHeightCm,

    @Schema(description = "모델이 입은 사이즈 표시 문자열", example = "M")
    String wornSize,

    @Schema(description = "착용 메모", example = "어깨가 넓은 편이라 한 치수 크게 입었습니다", nullable = true)
    String note,

    @Schema(description = "영문 착용 메모", nullable = true)
    String noteEn
) {
}
