package com.commercefoundry.domainlayer.product.application.info;

import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlock;
import com.commercefoundry.domainlayer.product.domain.model.ProductImage;
import java.util.List;

/**
 * 어드민 콘텐츠 블록 (#810) — 두 언어를 모두 담은 저장 값과, 블록 이미지를 이 상품의 갤러리 이미지로 푼 목록.
 *
 * @param images 블록에 고른 순서대로의 갤러리 이미지 — 지워졌거나 갤러리가 아닌 아이디는 빠져 있다
 */
public record ProductContentBlockAdminInfo(ProductContentBlock block, List<ProductImage> images) {

    public ProductContentBlockAdminInfo {
        images = List.copyOf(images);
    }

    /**
     * 블록마다 이미지를 푼다. 상품 미디어는 호출한 쪽이 이미 읽은 목록 하나로 넘긴다 — 블록마다 다시 읽지 않는다.
     *
     * @param blocks 노출 순서대로의 블록
     * @param productImages 이 상품의 미디어 전체(유형 무관)
     */
    public static List<ProductContentBlockAdminInfo> listOf(List<ProductContentBlock> blocks, List<ProductImage> productImages) {
        return blocks.stream().map(block -> new ProductContentBlockAdminInfo(block, block.imagesFrom(productImages))).toList();
    }
}
