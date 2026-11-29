package com.commercefoundry.domainlayer.product.adapter.in.admin.dto.item;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import lombok.Builder;

@Builder
@Schema(description = "어드민 상품 상세 콘텐츠 블록 — 두 언어를 모두 낸다")
public record ProductContentBlockAdminItem(

    @Schema(description = "블록 아이디. 교체마다 새로 발급한다", example = "4611686018427387910")
    String blockId,

    @Schema(description = "블록 유형 — CRAFT(제작 공정) · MATERIAL(소재) · FIT(착용 정보)",
        example = "{\"code\": \"CRAFT\", \"name\": \"제작 공정\", \"description\": \"옷이 만들어지는 과정을 소개합니다.\"}")
    CodeNameDescriptionMetadata type,

    @Schema(description = "노출 순서 (1부터)", example = "1")
    int displayOrder,

    @Schema(description = "제목", example = "손바느질로 마감한 깃")
    String title,

    @Schema(description = "영문 제목", nullable = true)
    String titleEn,

    @Schema(description = "정제해 저장한 본문 HTML", nullable = true)
    String bodyHtml,

    @Schema(description = "정제해 저장한 영문 본문 HTML", nullable = true)
    String bodyHtmlEn,

    @Schema(description = "블록 이미지 — 고른 순서대로의 이 상품 갤러리 이미지. 갤러리에서 지운 이미지는 빠진다")
    List<ProductImageAdminItem> images,

    @Schema(description = "착용 정보. FIT 블록이 아니면 null", nullable = true)
    ProductContentBlockFitAdminItem fit
) {
}
