package com.commercefoundry.domainlayer.product.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.ProductAdminAuditProcessor;
import com.commercefoundry.domainlayer.product.adapter.in.admin.presenter.ProductAdminPresenter;
import com.commercefoundry.domainlayer.product.application.command.ProductContentBlocksUpdateCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.info.ProductContentBlockAdminInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductContentBlocksReplaceInfo;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductContentBlockProcessor;
import com.commercefoundry.domainlayer.product.domain.model.ImageType;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlock;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlockFit;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlockType;
import com.commercefoundry.domainlayer.product.support.ProductFixtures;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 콘텐츠 블록 교체 Facade (#810) — 성공 · 실패 감사와 응답 모양(식별자 String · 두 언어 · sanitized). */
class ProductContentBlockAdminFacadeTest {

    private static final long PRODUCT_ID = 7L;
    private static final long ACTOR = 99L;

    private final ProductContentBlockProcessor processor = mock(ProductContentBlockProcessor.class);
    private final ProductAdminAuditProcessor audit = mock(ProductAdminAuditProcessor.class);
    private final ProductContentBlockAdminFacade facade = new ProductContentBlockAdminFacade(processor, new ProductAdminPresenter(), audit);
    private final ProductContentBlocksUpdateCommand command = new ProductContentBlocksUpdateCommand(PRODUCT_ID, 3, ACTOR, List.of());

    @Test
    @DisplayName("성공하면 감사를 SUCCESS 로 남기고, 식별자는 String · 블록은 두 언어 모두 · sanitized 는 그대로 응답한다")
    void auditsSuccessAndPresentsAdminShape() {
        var image = ProductFixtures.image(11, PRODUCT_ID, ImageType.GALLERY, 1);
        var craft = new ProductContentBlock(1001L, PRODUCT_ID, ProductContentBlockType.CRAFT, 1, "공정", "Craft", "<p>손바느질</p>", "<p>Hand</p>", null,
            List.of(11L));
        var fit = new ProductContentBlock(1002L, PRODUCT_ID, ProductContentBlockType.FIT, 2, "착용", null, null, null,
            new ProductContentBlockFit(165, "M", "넉넉해요", "Relaxed"), List.of());
        given(processor.replace(command)).willReturn(new ProductContentBlocksReplaceInfo(PRODUCT_ID, 4,
            ProductContentBlockAdminInfo.listOf(List.of(craft, fit), List.of(image)), true));

        var response = facade.replaceContentBlocks(command);

        verify(audit).productContentBlocksReplaced(ACTOR, PRODUCT_ID, true);
        assertThat(response.productId()).isEqualTo("7");
        assertThat(response.version()).isEqualTo(4);
        assertThat(response.sanitized()).isTrue();
        assertThat(response.contentBlocks()).hasSize(2);
        var first = response.contentBlocks().getFirst();
        assertThat(first.blockId()).isEqualTo("1001");
        assertThat(first.type().code()).isEqualTo("CRAFT");
        assertThat(first.displayOrder()).isEqualTo(1);
        assertThat(first.titleEn()).isEqualTo("Craft");
        assertThat(first.bodyHtmlEn()).isEqualTo("<p>Hand</p>");
        assertThat(first.images()).extracting(item -> item.imageId()).containsExactly("11");
        assertThat(first.fit()).isNull();
        var fitItem = response.contentBlocks().get(1).fit();
        assertThat(fitItem.modelHeightCm()).isEqualTo(165);
        assertThat(fitItem.wornSize()).isEqualTo("M");
        assertThat(fitItem.note()).isEqualTo("넉넉해요");
        assertThat(fitItem.noteEn()).isEqualTo("Relaxed");
    }

    @Test
    @DisplayName("실패하면 감사를 FAILURE 로 남기고 예외를 그대로 던진다")
    void auditsFailureAndRethrows() {
        given(processor.replace(command)).willThrow(new ProductException(ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT));

        assertThatThrownBy(() -> facade.replaceContentBlocks(command)).isInstanceOfSatisfying(ProductException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT));

        verify(audit).productContentBlocksReplaced(ACTOR, PRODUCT_ID, false);
    }
}
