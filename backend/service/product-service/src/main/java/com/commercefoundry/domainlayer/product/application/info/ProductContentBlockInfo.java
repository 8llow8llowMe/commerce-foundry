package com.commercefoundry.domainlayer.product.application.info;

import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlock;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlockFit;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlockType;
import com.commercefoundry.domainlayer.product.domain.model.ProductImage;
import com.commercefoundry.domainlayer.product.domain.model.ProductText;
import java.util.List;
import java.util.Locale;

/**
 * 고객 상품 상세의 콘텐츠 블록 하나 (#810). 표시 언어는 이미 골랐다 — {@code en} 계열 요청이면 영문 칸을, 영문이 비면 한국어를 칸마다 고른다
 * (상품명 · 설명과 같은 {@link ProductText} 규칙).
 *
 * @param bodyHtml 고른 언어의 정제된 본문. 두 언어 모두 없으면 null
 * @param images 블록에 고른 순서대로의 갤러리 이미지 — 지워졌거나 갤러리가 아닌 아이디는 빠져 있다
 * @param fit 착용 정보. FIT 이 아니면 null
 */
public record ProductContentBlockInfo(ProductContentBlockType type, String title, String bodyHtml, List<ProductImageInfo> images, Fit fit) {

    public ProductContentBlockInfo {
        images = List.copyOf(images);
    }

    /**
     * @param productImages 이 상품의 미디어 전체(유형 무관). 상세 조회가 이미 읽은 목록이다 — 블록마다 다시 읽지 않는다
     */
    public static ProductContentBlockInfo of(ProductContentBlock block, List<ProductImage> productImages, Locale locale) {
        return new ProductContentBlockInfo(
            block.type(),
            ProductText.select(locale, block.title(), block.titleEn()),
            ProductText.select(locale, block.bodyHtml(), block.bodyHtmlEn()),
            block.imagesFrom(productImages).stream().map(ProductImageInfo::from).toList(),
            Fit.of(block.fit(), locale)
        );
    }

    /** @param note 고른 언어의 메모 하나. 두 언어 모두 없으면 null */
    public record Fit(int modelHeightCm, String wornSize, String note) {

        static Fit of(ProductContentBlockFit fit, Locale locale) {
            return fit == null ? null : new Fit(fit.modelHeightCm(), fit.wornSize(), ProductText.select(locale, fit.note(), fit.noteEn()));
        }
    }
}
