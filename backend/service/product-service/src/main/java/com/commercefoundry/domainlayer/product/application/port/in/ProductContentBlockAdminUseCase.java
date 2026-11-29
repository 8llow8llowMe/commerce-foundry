package com.commercefoundry.domainlayer.product.application.port.in;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductContentBlocksAdminResponse;
import com.commercefoundry.domainlayer.product.application.command.ProductContentBlocksUpdateCommand;

/**
 * 어드민 상품 상세 콘텐츠 블록 (#810). 조회는 어드민 상품 상세({@link ProductAdminUseCase#getProduct})의 {@code contentBlocks} 가 맡는다.
 */
public interface ProductContentBlockAdminUseCase {

    /**
     * 블록 전체 교체. 본문 검증은 진입이, 그 밖은 여기서 거절한다 — 없는 상품 404 {@code PRODUCT_001}, 버전 불일치 409 {@code PRODUCT_010},
     * 유형과 착용 정보의 관계 400 {@code PRODUCT_005}, 이 상품의 갤러리 이미지가 아닌 블록 이미지 400 {@code PRODUCT_006}. 성공하면 상품 버전이 1 오른다.
     */
    ProductContentBlocksAdminResponse replaceContentBlocks(ProductContentBlocksUpdateCommand command);
}
