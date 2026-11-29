package com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.item.ProductContentBlockAdminItem;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import lombok.Builder;

@Builder
@Schema(description = "상품 상세 콘텐츠 블록 전체 교체 결과")
public record ProductContentBlocksAdminResponse(

    @Schema(description = "상품 아이디", example = "4611686018427387904")
    String productId,

    @Schema(description = "교체로 1 오른 상품 버전 — 다음 편집에 보낸다", example = "4")
    long version,

    @Schema(description = "저장한 블록 (노출 순서, 새 아이디)")
    List<ProductContentBlockAdminItem> contentBlocks,

    @Schema(description = "저장 전 정제로 본문이 바뀐 블록이 하나라도 있으면 true — 허용 목록 밖의 태그 · 속성 · 주소가 빠졌다")
    boolean sanitized
) {
}
