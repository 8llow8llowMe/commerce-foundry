package com.commercefoundry.domainlayer.product.application.command;

import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlockType;
import java.util.List;

/**
 * {@code PUT /api/v1/admin/products/{productId}/content-blocks} — 상세 조회 버전과 콘텐츠 블록 전체 (#810). 배열 위치가 노출 순서다.
 * 문자열은 진입 DTO 가 앞뒤 공백을 빼고 빈 값을 null 로 바꿔 넘긴다. 본문 HTML 은 아직 정제하지 않은 원문이다.
 */
public record ProductContentBlocksUpdateCommand(long productId, long version, long actorMemberId, List<Block> blocks) {

    public ProductContentBlocksUpdateCommand {
        blocks = List.copyOf(blocks);
    }

    /** @param fit FIT 블록의 착용 정보. 다른 유형에 오면 Processor 가 {@code PRODUCT_005} 로 거절한다 */
    public record Block(
        ProductContentBlockType type, String title, String titleEn, String bodyHtml, String bodyHtmlEn, List<Long> imageIds, Fit fit
    ) {

        public Block {
            imageIds = imageIds == null ? List.of() : List.copyOf(imageIds);
        }
    }

    public record Fit(int modelHeightCm, String wornSize, String note, String noteEn) {
    }
}
