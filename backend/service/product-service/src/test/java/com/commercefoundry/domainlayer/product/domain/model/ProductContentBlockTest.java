package com.commercefoundry.domainlayer.product.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 상세 콘텐츠 블록 도메인 불변식과 이미지 풀이 (#810). 사용자 오류는 Processor 가 먼저 막고, 여기는 DB check 와 같은 안전망이다. */
class ProductContentBlockTest {

    private static final long PRODUCT_ID = 100L;
    private static final ProductContentBlockFit FIT = new ProductContentBlockFit(165, "M", "넉넉하게 입었습니다", null);

    private static ProductContentBlock block(ProductContentBlockType type, ProductContentBlockFit fit, List<Long> imageIds) {
        return new ProductContentBlock(1L, PRODUCT_ID, type, 1, "제목", null, null, null, fit, imageIds);
    }

    @Test
    @DisplayName("FIT 은 착용 정보가 있어야 하고 그 밖의 유형은 착용 정보를 가질 수 없다")
    void fitIsCarriedOnlyByFitBlocks() {
        assertThatCode(() -> block(ProductContentBlockType.FIT, FIT, List.of())).doesNotThrowAnyException();
        assertThatCode(() -> block(ProductContentBlockType.CRAFT, null, List.of())).doesNotThrowAnyException();
        assertThatCode(() -> block(ProductContentBlockType.MATERIAL, null, List.of())).doesNotThrowAnyException();

        assertThatThrownBy(() -> block(ProductContentBlockType.FIT, null, List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> block(ProductContentBlockType.CRAFT, FIT, List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> block(ProductContentBlockType.MATERIAL, FIT, List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @EnumSource(ProductContentBlockType.class)
    @DisplayName("착용 정보를 갖는 유형은 FIT 하나다")
    void onlyFitCarriesFit(ProductContentBlockType type) {
        assertThat(type.carriesFit()).isEqualTo(type == ProductContentBlockType.FIT);
    }

    @Test
    @DisplayName("이미지는 0~4개이고 한 블록에 같은 이미지가 둘 있을 수 없다")
    void imagesAreUpToFourAndDistinct() {
        assertThatCode(() -> block(ProductContentBlockType.CRAFT, null, List.of(1L, 2L, 3L, 4L))).doesNotThrowAnyException();

        assertThatThrownBy(() -> block(ProductContentBlockType.CRAFT, null, List.of(1L, 2L, 3L, 4L, 5L))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> block(ProductContentBlockType.CRAFT, null, List.of(1L, 1L))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("제목은 1~60자(영문은 60자 이하)이고 순서는 1부터다")
    void titleAndOrderBounds() {
        assertThatCode(() -> new ProductContentBlock(1L, PRODUCT_ID, ProductContentBlockType.CRAFT, 1, "가".repeat(60), "a".repeat(60), null, null, null,
            List.of())).doesNotThrowAnyException();

        assertThatThrownBy(() -> new ProductContentBlock(1L, PRODUCT_ID, ProductContentBlockType.CRAFT, 1, " ", null, null, null, null, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProductContentBlock(1L, PRODUCT_ID, ProductContentBlockType.CRAFT, 1, "가".repeat(61), null, null, null, null, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProductContentBlock(1L, PRODUCT_ID, ProductContentBlockType.CRAFT, 1, "제목", "a".repeat(61), null, null, null, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProductContentBlock(1L, PRODUCT_ID, ProductContentBlockType.CRAFT, 0, "제목", null, null, null, null, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {99, 251, 0, -1})
    @DisplayName("모델 키는 100~250cm 다")
    void modelHeightBounds(int height) {
        assertThatThrownBy(() -> new ProductContentBlockFit(height, "M", null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> new ProductContentBlockFit(100, "M", null, null)).doesNotThrowAnyException();
        assertThatCode(() -> new ProductContentBlockFit(250, "M", null, null)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("착용 사이즈는 1~20자이고 메모는 200자 이하다")
    void fitTextBounds() {
        assertThatCode(() -> new ProductContentBlockFit(165, "a".repeat(20), "가".repeat(200), "a".repeat(200))).doesNotThrowAnyException();

        assertThatThrownBy(() -> new ProductContentBlockFit(165, " ", null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProductContentBlockFit(165, "a".repeat(21), null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProductContentBlockFit(165, "M", "가".repeat(201), null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProductContentBlockFit(165, "M", null, "a".repeat(201))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("이미지 풀이는 고른 순서대로 이 상품의 갤러리 이미지만 낸다 — 대표 · 영상 · 다른 상품 · 지워진 아이디는 건너뛴다")
    void imagesFromKeepsPickedOrderAndGalleryOfThisProductOnly() {
        var gallery1 = new ProductImage(11, PRODUCT_ID, ImageType.GALLERY, "https://cdn.example.com/11.jpg", 600, 800, "a", 1, null);
        var gallery2 = new ProductImage(12, PRODUCT_ID, ImageType.GALLERY, "https://cdn.example.com/12.jpg", 600, 800, "b", 2, null);
        var thumbnail = new ProductImage(13, PRODUCT_ID, ImageType.THUMBNAIL, "https://cdn.example.com/13.jpg", 600, 800, "t", 0, null);
        var video = new ProductImage(14, PRODUCT_ID, ImageType.VIDEO, "https://cdn.example.com/14.mp4", 1080, 1920, "v", 1, "https://cdn.example.com/14.jpg");
        var foreign = new ProductImage(15, PRODUCT_ID + 1, ImageType.GALLERY, "https://cdn.example.com/15.jpg", 600, 800, "f", 1, null);
        // 블록 이미지는 4개까지라 대표 · 영상과 다른 상품 · 지워진 아이디를 두 블록으로 나눠 본다
        var picked = block(ProductContentBlockType.CRAFT, null, List.of(12L, 13L, 14L, 11L));
        var gone = block(ProductContentBlockType.CRAFT, null, List.of(15L, 99L));

        assertThat(picked.imagesFrom(List.of(gallery1, gallery2, thumbnail, video, foreign))).containsExactly(gallery2, gallery1);
        assertThat(gone.imagesFrom(List.of(gallery1, gallery2, thumbnail, video, foreign))).isEmpty();
        assertThat(picked.imagesFrom(List.of())).isEmpty();
        assertThat(block(ProductContentBlockType.CRAFT, null, List.of()).imagesFrom(List.of(gallery1))).isEmpty();
    }

    @Test
    @DisplayName("유형 표시 문구는 영문 요청이면 영문, 그 밖에는 한국어다")
    void typeMetadataFollowsLocale() {
        assertThat(ProductContentBlockType.CRAFT.toMetadata().name()).isEqualTo("제작 공정");
        assertThat(ProductContentBlockType.FIT.toMetadata(Locale.KOREAN).name()).isEqualTo("착용 정보");
        assertThat(ProductContentBlockType.FIT.toMetadata(Locale.forLanguageTag("en-US")).name()).isEqualTo("Fit");
        assertThat(ProductContentBlockType.MATERIAL.toMetadata(Locale.ENGLISH).code()).isEqualTo("MATERIAL");
    }
}
