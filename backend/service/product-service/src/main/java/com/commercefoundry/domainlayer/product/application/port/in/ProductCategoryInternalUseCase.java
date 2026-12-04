package com.commercefoundry.domainlayer.product.application.port.in;

import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.ProductCategoryInternalResponse;
import java.util.List;

public interface ProductCategoryInternalUseCase {

    /**
     * 리포트용 상품 대표 카테고리 벌크 조회 ({@code api-design-guide.md} §1-3, #220 PR2). 중복은 첫 등장 순서로 합치고, 없는 아이디는 응답에서 뺀다.
     * 숨김 · 삭제 상품도 돌려준다.
     *
     * @param productIds 검증을 통과한 1~100개의 양수 아이디
     */
    ProductCategoryInternalResponse getCategories(List<Long> productIds);

    List<String> existingCategoryIds(List<Long> categoryIds);
}
