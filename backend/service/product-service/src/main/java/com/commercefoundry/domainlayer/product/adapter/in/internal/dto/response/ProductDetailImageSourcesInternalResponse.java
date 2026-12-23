package com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response;

import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.item.ProductDetailImageSourceInternalItem;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import lombok.Builder;

@Builder
@Schema(description = "상품 본문의 외부 이미지 출처 조회 응답")
public record ProductDetailImageSourcesInternalResponse(

    @Schema(description = "상품 아이디", example = "7301")
    String productId,

    @Schema(description = "읽은 상품 버전. 교체 요청에 그대로 보낸다", example = "3")
    long version,

    @Schema(description = "국문 · 영문 본문의 img[src] 중 이관할 https 주소. 본문에 처음 나온 순서로 한 번씩, 최대 100건. 우리 공개 이미지는 담지 않는다")
    List<ProductDetailImageSourceInternalItem> sources,

    @Schema(description = "미해결 참조 수 — 값이 있는 img[src] 중 우리 공개 이미지가 아닌 것. 같은 주소를 여러 번 쓰면 그만큼 세고, "
        + "sources 에 없는 https 아닌 주소(//, http://, data: 등)도 센다. 교체 응답과 같은 규칙이다", example = "4")
    int unresolvedReferences,

    @Schema(description = "100건을 넘거나 2048자를 넘어 sources 에서 빠진 https 주소가 있다", example = "false")
    boolean truncated
) {
}
