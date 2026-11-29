package com.commercefoundry.domainlayer.product.adapter.in.web.dto.item;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import lombok.Builder;

@Builder
@Schema(description = "상품 상세 콘텐츠 블록 — 제작 공정 · 소재 · 체형별 착용 정보")
public record ProductContentBlockItem(

    @Schema(description = "블록 유형 — CRAFT(제작 공정) · MATERIAL(소재) · FIT(착용 정보). name/description 은 Accept-Language 의 en 계열이면 영어",
        example = "{\"code\": \"CRAFT\", \"name\": \"제작 공정\", \"description\": \"옷이 만들어지는 과정을 소개합니다.\"}")
    CodeNameDescriptionMetadata type,

    @Schema(description = "제목 — en 계열 요청이면 영문, 영문이 비면 한국어", example = "손바느질로 마감한 깃")
    String title,

    @Schema(description = "본문 HTML — 서버가 정제해 저장한 값이지만 클라이언트도 허용 목록 방식으로 sanitize 한 뒤 렌더한다. en 계열 요청이면 영문, 영문이 비면 한국어",
        example = "<p>깃은 손으로 감쳐 마감했습니다.</p>", nullable = true)
    String bodyHtml,

    @Schema(description = "블록 이미지 — 운영자가 고른 순서대로의 상세 갤러리 이미지(mediaType 은 항상 IMAGE). 없으면 빈 배열")
    List<ProductImageItem> images,

    @Schema(description = "착용 정보. FIT 블록이 아니면 null", nullable = true)
    ProductContentBlockFitItem fit
) {
}
