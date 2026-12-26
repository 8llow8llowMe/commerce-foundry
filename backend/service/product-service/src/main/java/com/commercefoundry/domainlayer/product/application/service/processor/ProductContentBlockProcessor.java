package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.command.ProductContentBlocksUpdateCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.info.ProductContentBlockAdminInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductContentBlocksReplaceInfo;
import com.commercefoundry.domainlayer.product.application.port.out.ProductContentBlockRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductImageRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.ImageType;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlock;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlockFit;
import com.commercefoundry.domainlayer.product.domain.model.ProductImage;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 상품 상세 콘텐츠 블록 전체 교체 (#810).
 *
 * <p>순서 — 구성(유형과 착용 정보) 판정 → 상품 미디어 한 번 읽기 → 상품 · 버전 확인 → 블록 이미지 소속 판정 → 본문 정제 → 버전 CAS → 블록 교체.
 * 버전 CAS({@code bumpVersion})가 상품 행을 잠가 같은 상품의 옵션 · 이미지 · 맞춤 제작 · 블록 편집과 직렬화한다 — 늦은 쪽은 0행이라 409 {@code PRODUCT_010} 이다.
 * 블록은 같은 내용이어도 아이디를 새로 발급하고 버전을 올린다(계약 §2-21 — 비교 없이 단순한 전체 교체).
 */
@Component
@RequiredArgsConstructor
public class ProductContentBlockProcessor {

    private final ProductRepositoryPort productRepositoryPort;
    private final ProductImageRepositoryPort productImageRepositoryPort;
    private final ProductContentBlockRepositoryPort productContentBlockRepositoryPort;
    private final ProductDescriptionSanitizer productDescriptionSanitizer;
    private final SnowflakeIdGenerator snowflakeIdGenerator;

    /**
     * @throws ProductException 404 {@code PRODUCT_001} · 409 {@code PRODUCT_010} · 400 {@code PRODUCT_005} · 400 {@code PRODUCT_006}
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ProductContentBlocksReplaceInfo replace(ProductContentBlocksUpdateCommand command) {
        validateComposition(command.blocks());
        long productId = command.productId();
        // 이미지를 먼저, 버전을 나중에 읽는다. 사이에 이미지 수정이 커밋되면 없는 이미지(400)가 아니라 버전 충돌(409)로 드러난다.
        List<ProductImage> images = productImageRepositoryPort.findAllByProductId(productId);
        Product current = productRepositoryPort.findAllByIdsIncludingHidden(List.of(productId)).stream().findFirst()
            .filter(product -> !product.isDeleted())
            .orElseThrow(() -> new ProductException(ProductErrorCode.NOT_FOUND_PRODUCT));
        if (current.version() == null || current.version() != command.version()) {
            throw new ProductException(ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT);
        }
        validateImages(productId, command.blocks(), images);

        boolean sanitized = false;
        List<ProductContentBlock> next = new ArrayList<>(command.blocks().size());
        for (ProductContentBlocksUpdateCommand.Block input : command.blocks()) {
            ProductDescriptionSanitizer.Result body = productDescriptionSanitizer.sanitize(input.bodyHtml());
            ProductDescriptionSanitizer.Result bodyEn = productDescriptionSanitizer.sanitize(input.bodyHtmlEn());
            sanitized |= body.changed() || bodyEn.changed();
            next.add(new ProductContentBlock(snowflakeIdGenerator.generateId(), productId, input.type(), next.size() + 1,
                input.title(), input.titleEn(), blankToNull(body.html()), blankToNull(bodyEn.html()), fitOf(input.fit()), input.imageIds()));
        }

        productRepositoryPort.bumpVersion(productId, command.version());
        productContentBlockRepositoryPort.replaceAll(productId, next);
        return new ProductContentBlocksReplaceInfo(productId, command.version() + 1, ProductContentBlockAdminInfo.listOf(next, images), sanitized);
    }

    /** FIT 블록은 착용 정보가 반드시 있고, 다른 유형은 보내지 않는다 — 판정 규칙은 {@code ProductContentBlockType#carriesFit} 이다. */
    private static void validateComposition(List<ProductContentBlocksUpdateCommand.Block> blocks) {
        for (int index = 0; index < blocks.size(); index++) {
            var block = blocks.get(index);
            if (block.type().carriesFit() && block.fit() == null) {
                throw new ProductException(ProductErrorCode.PRODUCT_CONTENT_BLOCK_INVALID, (index + 1) + "번째 FIT 블록에 착용 정보(fit)가 없습니다");
            }
            if (!block.type().carriesFit() && block.fit() != null) {
                throw new ProductException(ProductErrorCode.PRODUCT_CONTENT_BLOCK_INVALID,
                    (index + 1) + "번째 블록은 " + block.type().name() + " 유형이라 착용 정보(fit)를 보낼 수 없습니다");
            }
        }
    }

    /** 이 상품의 갤러리 이미지만, 한 블록에 한 번씩. 받아들이지 않은 아이디를 모두 모아 한 번에 알린다. */
    private static void validateImages(long productId, List<ProductContentBlocksUpdateCommand.Block> blocks, List<ProductImage> images) {
        // 저장소가 이 상품 미디어만 돌려주지만, 읽기(ProductContentBlock.imagesFrom)와 같은 판정으로 소속까지 한 번 더 본다
        Set<Long> galleryIds = images.stream()
            .filter(image -> image.imageType() == ImageType.GALLERY && image.productId() == productId)
            .map(ProductImage::id)
            .collect(Collectors.toSet());
        Set<Long> rejected = new LinkedHashSet<>();
        for (var block : blocks) {
            Set<Long> seen = new HashSet<>();
            for (Long imageId : block.imageIds()) {
                if (!galleryIds.contains(imageId) || !seen.add(imageId)) {
                    rejected.add(imageId);
                }
            }
        }
        if (!rejected.isEmpty()) {
            throw new ProductException(ProductErrorCode.PRODUCT_CONTENT_BLOCK_IMAGE_INVALID,
                rejected.stream().map(String::valueOf).collect(Collectors.joining(", ")));
        }
    }

    private static ProductContentBlockFit fitOf(ProductContentBlocksUpdateCommand.Fit fit) {
        return fit == null ? null : new ProductContentBlockFit(fit.modelHeightCm(), fit.wornSize(), fit.note(), fit.noteEn());
    }

    /** 정제로 내용이 모두 빠지면(스크립트만 있던 본문) 빈 본문이 아니라 없음으로 둔다. */
    private static String blankToNull(String html) {
        return html == null || html.isBlank() ? null : html;
    }
}
