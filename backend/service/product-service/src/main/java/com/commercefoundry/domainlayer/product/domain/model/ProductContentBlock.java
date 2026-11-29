package com.commercefoundry.domainlayer.product.domain.model;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 상품 상세 콘텐츠 블록 하나 (#810) — 제작 공정 · 소재 · 착용 정보. 상품마다 0~10개이고 교체는 전체 교체다(아이디를 다시 발급한다).
 *
 * <p>블록 이미지는 새로 올리지 않고 이 상품의 갤러리 이미지를 가리킨다({@link #imageIds}). 갤러리 이미지를 지우면 참조도 함께 지워지고 블록은 남는다.
 * 읽을 때는 {@link #imagesFrom} 으로 지금 남아 있는 갤러리 이미지로만 풀어 낸다 — 대표로 바뀐 이미지 · 다른 상품 이미지는 내지 않는다.
 *
 * <p>사용자 오류(유형과 착용 정보의 관계 · 이미지 소속)는 Processor 가 저장 전에 {@code PRODUCT_005} · {@code PRODUCT_006} 로 거절한다.
 * 여기의 예외는 그 판정을 비켜 온 값(프로그래밍 오류)에 대한 안전망이다.
 *
 * @param displayOrder 노출 순서(1부터, 요청 배열 위치)
 * @param title 한국어 제목(1~60자)
 * @param titleEn 영문 제목(60자 이하). 없으면 null
 * @param bodyHtml 정제한 한국어 본문 HTML. 없으면 null
 * @param bodyHtmlEn 정제한 영문 본문 HTML. 없으면 null
 * @param fit 착용 정보 — {@link ProductContentBlockType#FIT} 이면 필수, 그 밖에는 null
 * @param imageIds 블록 이미지(갤러리 이미지 아이디) 노출 순서 — 0~4개, 중복 없음
 */
public record ProductContentBlock(
    long id, long productId, ProductContentBlockType type, int displayOrder, String title, String titleEn,
    String bodyHtml, String bodyHtmlEn, ProductContentBlockFit fit, List<Long> imageIds
) {

    public static final int MAX_BLOCKS = 10;
    public static final int MAX_IMAGES = 4;
    public static final int TITLE_MAX_LENGTH = 60;

    public ProductContentBlock {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(title, "title");
        imageIds = List.copyOf(imageIds);
        if (displayOrder < 1) {
            throw new IllegalArgumentException("displayOrder must start at 1: " + displayOrder);
        }
        if (title.isBlank() || title.length() > TITLE_MAX_LENGTH || titleEn != null && titleEn.length() > TITLE_MAX_LENGTH) {
            throw new IllegalArgumentException("title must be 1~60 characters");
        }
        // DB check ck_product_content_block_fit_fields 와 같은 규칙이다
        if (type.carriesFit() != (fit != null)) {
            throw new IllegalArgumentException("fit is required only for FIT. blockId=" + id + ", type=" + type);
        }
        if (imageIds.size() > MAX_IMAGES || new HashSet<>(imageIds).size() != imageIds.size()) {
            throw new IllegalArgumentException("imageIds must be 0~4 distinct ids. blockId=" + id);
        }
    }

    /**
     * 블록 이미지를 상품 미디어에서 찾아 블록에 고른 순서대로 돌려준다. 이 상품의 갤러리 이미지만 — 지워졌거나 대표 · 영상으로 바뀐 아이디는 건너뛴다.
     *
     * @param productImages 이 상품의 미디어 전체(유형 무관). 상세 조회가 이미 읽은 목록을 그대로 넘긴다 — 블록마다 다시 읽지 않는다
     */
    public List<ProductImage> imagesFrom(Collection<ProductImage> productImages) {
        if (imageIds.isEmpty()) {
            return List.of();
        }
        Map<Long, ProductImage> galleryById = new LinkedHashMap<>();
        for (ProductImage image : productImages) {
            if (image.imageType() == ImageType.GALLERY && image.productId() == productId) {
                galleryById.put(image.id(), image);
            }
        }
        return imageIds.stream().map(galleryById::get).filter(Objects::nonNull).toList();
    }
}
