package com.commercefoundry.domainlayer.product.adapter.in.web.dto.item;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;

@Builder
@Schema(description = "체형별 착용 정보 (FIT 블록)")
public record ProductContentBlockFitItem(

    @Schema(description = "모델 키(cm)", example = "165")
    int modelHeightCm,

    @Schema(description = "모델이 입은 사이즈", example = "M")
    String wornSize,

    @Schema(description = "착용 메모 — Accept-Language 의 en 계열이면 영문, 영문이 비면 한국어. 둘 다 없으면 null",
        example = "어깨가 넓은 편이라 한 치수 크게 입었습니다", nullable = true)
    String note
) {
}
