package com.commercefoundry.domainlayer.product.application.info;

import java.util.List;

/**
 * 콘텐츠 블록 전체 교체 결과 (#810).
 *
 * @param version 교체로 1 오른 상품 버전 — 다음 편집이 보낼 값
 * @param contentBlocks 저장한 블록(새 아이디, 노출 순서대로)
 * @param sanitized 저장 전 정제로 본문이 바뀐 블록이 하나라도 있다
 */
public record ProductContentBlocksReplaceInfo(long productId, long version, List<ProductContentBlockAdminInfo> contentBlocks, boolean sanitized) {

    public ProductContentBlocksReplaceInfo {
        contentBlocks = List.copyOf(contentBlocks);
    }
}
