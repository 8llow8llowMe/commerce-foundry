package com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response;

import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.item.ProductCategoryInternalItem;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import lombok.Builder;

@Builder
@Schema(description = "리포트용 상품 대표 카테고리 벌크 조회 응답")
public record ProductCategoryInternalResponse(

    @Schema(description = "요청 순서(중복 제거 후)의 상품. 숨김 · 삭제 상품도 담는다. 없는 아이디와 카테고리 경로를 풀지 못한 상품(데이터 이상)은 빠진다")
    List<ProductCategoryInternalItem> products
) {
}
