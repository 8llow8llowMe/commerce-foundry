package com.commercefoundry.domainlayer.product.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.product.application.command.ProductContentBlocksUpdateCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductContentBlocksUpdateCommand.Block;
import com.commercefoundry.domainlayer.product.application.command.ProductContentBlocksUpdateCommand.Fit;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.port.out.ProductContentBlockRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductImageRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.ImageType;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlock;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlockType;
import com.commercefoundry.domainlayer.product.support.ProductFixtures;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

/** 상세 콘텐츠 블록 전체 교체 (#810) — 판정 순서, 버전 직렬화, 이미지 소속, 정제 플래그. */
class ProductContentBlockProcessorTest {

    private static final long PRODUCT_ID = 7L;
    private static final long ACTOR = 99L;
    private static final long GALLERY_A = 11L;
    private static final long GALLERY_B = 12L;
    private static final long THUMBNAIL = 13L;
    private static final long VIDEO = 14L;
    private static final long FOREIGN = 15L;

    private final ProductRepositoryPort products = mock(ProductRepositoryPort.class);
    private final ProductImageRepositoryPort images = mock(ProductImageRepositoryPort.class);
    private final ProductContentBlockRepositoryPort blocks = mock(ProductContentBlockRepositoryPort.class);
    private final SnowflakeIdGenerator ids = mock(SnowflakeIdGenerator.class);
    private final ProductContentBlockProcessor processor = new ProductContentBlockProcessor(products, images, blocks, new ProductDescriptionSanitizer(), ids);

    private void givenProductWithMedia() {
        given(products.findAllByIdsIncludingHidden(List.of(PRODUCT_ID))).willReturn(List.of(ProductFixtures.product(PRODUCT_ID)));
        given(images.findAllByProductId(PRODUCT_ID)).willReturn(List.of(
            ProductFixtures.image(GALLERY_A, PRODUCT_ID, ImageType.GALLERY, 1),
            ProductFixtures.image(GALLERY_B, PRODUCT_ID, ImageType.GALLERY, 2),
            ProductFixtures.image(THUMBNAIL, PRODUCT_ID, ImageType.THUMBNAIL, 0),
            ProductFixtures.video(VIDEO, PRODUCT_ID, 1),
            ProductFixtures.image(FOREIGN, PRODUCT_ID + 1, ImageType.GALLERY, 1)));
        given(ids.generateId()).willReturn(1001L, 1002L, 1003L, 1004L);
    }

    private static ProductContentBlocksUpdateCommand command(long version, Block... blocks) {
        return new ProductContentBlocksUpdateCommand(PRODUCT_ID, version, ACTOR, List.of(blocks));
    }

    private static Block craft(String bodyHtml, Long... imageIds) {
        return new Block(ProductContentBlockType.CRAFT, "공정", null, bodyHtml, null, List.of(imageIds), null);
    }

    private static Block fitBlock() {
        return new Block(ProductContentBlockType.FIT, "착용", "Fit", null, null, List.of(), new Fit(165, "M", "넉넉해요", null));
    }

    private static void assertCode(Runnable call, ProductErrorCode code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(ProductException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
    }

    @Test
    @DisplayName("배열 위치가 노출 순서이고 블록마다 새 아이디를 받으며, 버전 CAS 뒤에 저장하고 버전을 1 올려 돌려준다")
    void replacesWithNewIdsInArrayOrderAndBumpsVersion() {
        givenProductWithMedia();

        var info = processor.replace(command(0, craft("<p>손바느질</p>", GALLERY_B, GALLERY_A), fitBlock()));

        assertThat(info.productId()).isEqualTo(PRODUCT_ID);
        assertThat(info.version()).isEqualTo(1);
        assertThat(info.sanitized()).isFalse();
        verify(products).bumpVersion(PRODUCT_ID, 0);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ProductContentBlock>> saved = ArgumentCaptor.forClass(List.class);
        verify(blocks).replaceAll(org.mockito.ArgumentMatchers.eq(PRODUCT_ID), saved.capture());
        assertThat(saved.getValue()).extracting(ProductContentBlock::id).containsExactly(1001L, 1002L);
        assertThat(saved.getValue()).extracting(ProductContentBlock::displayOrder).containsExactly(1, 2);
        assertThat(saved.getValue()).extracting(ProductContentBlock::type).containsExactly(ProductContentBlockType.CRAFT, ProductContentBlockType.FIT);
        assertThat(saved.getValue().getFirst().imageIds()).containsExactly(GALLERY_B, GALLERY_A);
        assertThat(saved.getValue().get(1).fit().wornSize()).isEqualTo("M");
        // 응답은 방금 저장한 블록이고 블록 이미지는 위에서 읽은 갤러리 이미지로 푼다
        assertThat(info.contentBlocks()).hasSize(2);
        assertThat(info.contentBlocks().getFirst().images()).extracting(image -> image.id()).containsExactly(GALLERY_B, GALLERY_A);
    }

    @Test
    @DisplayName("빈 배열은 블록을 모두 지우고 버전은 오른다")
    void emptyBlocksClearEverything() {
        givenProductWithMedia();

        var info = processor.replace(command(0));

        assertThat(info.contentBlocks()).isEmpty();
        assertThat(info.version()).isEqualTo(1);
        verify(products).bumpVersion(PRODUCT_ID, 0);
        verify(blocks).replaceAll(PRODUCT_ID, List.of());
    }

    @Test
    @DisplayName("본문은 허용 목록으로 정제해 저장하고 바뀌었으면 sanitized 다 — 영문 본문이 스크립트뿐이면 없음으로 저장한다")
    void sanitizesBodiesAndReportsWhetherAnythingChanged() {
        givenProductWithMedia();
        var dirty = new Block(ProductContentBlockType.MATERIAL, "소재", null, "<p>면</p><script>alert(1)</script>", "<script>x</script>", List.of(), null);

        var info = processor.replace(command(0, dirty));

        assertThat(info.sanitized()).isTrue();
        var stored = info.contentBlocks().getFirst().block();
        assertThat(stored.bodyHtml()).isEqualTo("<p>면</p>");
        assertThat(stored.bodyHtmlEn()).isNull();
    }

    @Test
    @DisplayName("허용 목록 안의 본문은 정제 플래그가 꺼져 있다")
    void cleanBodiesDoNotRaiseTheFlag() {
        givenProductWithMedia();

        var info = processor.replace(command(0, craft("<p>손바느질</p>"), craft(null)));

        assertThat(info.sanitized()).isFalse();
        assertThat(info.contentBlocks().get(1).block().bodyHtml()).isNull();
    }

    @Test
    @DisplayName("버전이 다르면 409 PRODUCT_010 이고 버전 CAS · 저장 · 이미지 판정 어느 것도 하지 않는다")
    void staleVersionIsRejectedBeforeAnyWrite() {
        givenProductWithMedia();

        assertCode(() -> processor.replace(command(5, craft(null, GALLERY_A))), ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT);

        assertThat(ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT.getCode()).isEqualTo("PRODUCT_010");
        verify(products, never()).bumpVersion(anyLong(), anyLong());
        verify(blocks, never()).replaceAll(anyLong(), anyList());
        verifyNoInteractions(images);
    }

    @Test
    @DisplayName("없는 상품과 삭제된 상품은 404 PRODUCT_001 이다")
    void missingOrDeletedProductIsNotFound() {
        given(products.findAllByIdsIncludingHidden(List.of(PRODUCT_ID))).willReturn(List.of());
        assertCode(() -> processor.replace(command(0)), ProductErrorCode.NOT_FOUND_PRODUCT);

        given(products.findAllByIdsIncludingHidden(List.of(PRODUCT_ID))).willReturn(List.of(ProductFixtures.deletedProduct(PRODUCT_ID)));
        assertCode(() -> processor.replace(command(0)), ProductErrorCode.NOT_FOUND_PRODUCT);

        verify(blocks, never()).replaceAll(anyLong(), anyList());
    }

    @ParameterizedTest
    @ValueSource(longs = {THUMBNAIL, VIDEO, FOREIGN, 999L})
    @DisplayName("이 상품의 갤러리 이미지가 아닌 블록 이미지(대표 · 영상 · 다른 상품 · 없는 아이디)는 400 PRODUCT_006 이고 저장하지 않는다")
    void imagesOutsideThisProductsGalleryAreRejected(long imageId) {
        givenProductWithMedia();

        assertThatThrownBy(() -> processor.replace(command(0, craft(null, GALLERY_A, imageId))))
            .isInstanceOfSatisfying(ProductException.class, exception -> {
                assertThat(exception.getErrorCode()).isEqualTo(ProductErrorCode.PRODUCT_CONTENT_BLOCK_IMAGE_INVALID);
                assertThat(exception.getMessage()).contains(String.valueOf(imageId)).doesNotContain(String.valueOf(GALLERY_A));
            });

        verify(products, never()).bumpVersion(anyLong(), anyLong());
        verify(blocks, never()).replaceAll(anyLong(), anyList());
    }

    @Test
    @DisplayName("한 블록에 같은 이미지가 둘이면 400 이지만 다른 블록이 같은 이미지를 고르는 것은 괜찮다")
    void duplicateImageIsRejectedWithinABlockButAllowedAcrossBlocks() {
        givenProductWithMedia();

        assertCode(() -> processor.replace(command(0, craft(null, GALLERY_A, GALLERY_A))), ProductErrorCode.PRODUCT_CONTENT_BLOCK_IMAGE_INVALID);

        var info = processor.replace(command(0, craft(null, GALLERY_A), craft(null, GALLERY_A, GALLERY_B)));
        assertThat(info.contentBlocks()).hasSize(2);
    }

    @Test
    @DisplayName("받아들이지 않은 이미지 아이디는 모두 모아 한 번에 알린다")
    void reportsEveryRejectedImageId() {
        givenProductWithMedia();

        assertThatThrownBy(() -> processor.replace(command(0, craft(null, THUMBNAIL), craft(null, VIDEO, FOREIGN))))
            .isInstanceOfSatisfying(ProductException.class, exception -> assertThat(exception.getMessage())
                .contains(String.valueOf(THUMBNAIL)).contains(String.valueOf(VIDEO)).contains(String.valueOf(FOREIGN)));
    }

    @Test
    @DisplayName("FIT 이 아닌 블록에 fit 을 보내면 400 PRODUCT_005 이고 몇 번째 블록인지 알린다 — 상품은 읽지도 않는다")
    void fitOnNonFitBlockIsRejected() {
        var misused = new Block(ProductContentBlockType.CRAFT, "공정", null, null, null, List.of(), new Fit(165, "M", null, null));

        assertThatThrownBy(() -> processor.replace(command(0, craft(null), misused)))
            .isInstanceOfSatisfying(ProductException.class, exception -> {
                assertThat(exception.getErrorCode()).isEqualTo(ProductErrorCode.PRODUCT_CONTENT_BLOCK_INVALID);
                assertThat(exception.getMessage()).contains("2번째").contains("CRAFT");
            });

        verifyNoInteractions(products, images, blocks);
    }

    @Test
    @DisplayName("FIT 블록에 fit 이 없으면 400 PRODUCT_005 다")
    void fitBlockWithoutFitIsRejected() {
        var missing = new Block(ProductContentBlockType.FIT, "착용", null, null, null, List.of(), null);

        assertCode(() -> processor.replace(command(0, missing)), ProductErrorCode.PRODUCT_CONTENT_BLOCK_INVALID);

        verifyNoInteractions(products, images, blocks);
    }
}
