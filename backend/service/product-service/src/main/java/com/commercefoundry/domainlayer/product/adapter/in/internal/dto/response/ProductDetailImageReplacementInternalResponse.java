package com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;

@Builder
@Schema(description = "상품 본문의 관리 이미지 교체 응답. 개수는 replacedImages 를 빼면 고유 주소가 아니라 국문 · 영문 본문의 참조 수다")
public record ProductDetailImageReplacementInternalResponse(

    @Schema(description = "상품 아이디", example = "7301")
    String productId,

    @Schema(description = "교체 뒤 상품 버전. 교체가 0건이면 저장하지 않아 요청한 버전 그대로다", example = "4")
    long version,

    @Schema(description = "관리 이미지로 바꾼 참조 수", example = "3")
    int replacedReferences,

    @Schema(description = "참조가 하나 이상 바뀐 승인(원본 해시)의 수. replacedReferences 가 0 이면 0 이다", example = "2")
    int replacedImages,

    @Schema(description = "결과 본문의 미해결 참조 수 — 값이 있는 img[src] 중 우리 공개 이미지가 아닌 것. 출처 조회와 같은 규칙이다", example = "1")
    int unresolvedReferences,

    @Schema(description = "승인은 있지만 관리 객체가 없거나 승인한 내용과 달라 원문을 둔 참조 수. unresolvedReferences 에 포함된다", example = "0")
    int unconfirmedReferences,

    @Schema(description = "교체한 본문을 저장 전에 정제하면서 허용 목록 밖의 내용이 빠졌다. 남은 원본 이미지가 바뀌는 정제면 저장하지 않고 409 로 거절한다", example = "false")
    boolean sanitized
) {
}
