package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.command.ProductCreateCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductDraftApplyToProductCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.domain.model.ImageType;
import com.commercefoundry.domainlayer.product.domain.model.ProductImageFormat;
import com.commercefoundry.domainlayer.product.domain.model.ProductImageManagedSource;
import com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraft;
import com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftImage;
import com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftImageSource;
import com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftImageType;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.IntStream;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * AI 상품 초안을 상품 등록 명령으로 옮긴다 (#359 C2). 상품 정보는 운영자가 검토해 보낸 값 그대로이고, 이미지는 초안에 고정한 원본을 그 순서 · 유형으로 붙인다(D15 —
 * 적용 화면에서 새 업로드는 받지 않는다). 초안은 productdraft 컨텍스트의 domain model 로만 받는다({@code architecture-guide.md} §3 허용 목록 2).
 *
 * <p><b>요청 hash</b> — 정규 JSON {@code ["product-draft-apply/v1", 검토한 등록 값(만든 어드민 · 이미지 제외), 대체 텍스트, 정렬한 확인 속성]} 의 UTF-8 SHA-256 소문자 hex 다.
 * 같은 hash 의 재시도는 같은 상품을 돌려주고, 다른 hash 는 409 다. 만든 어드민은 넣지 않는다 — 다른 운영자가 같은 값을 다시 보내도 같은 요청이다.
 */
@Component
public class ProductFromDraftProcessor {

    static final String HASH_VERSION = "product-draft-apply/v1";
    static final String TO_PRODUCT_HASH_VERSION = "product-draft-apply-to-product/v1";
    /** 정규 JSON 은 Jackson 기본값으로 쓴다 — 서비스 Jackson 설정이 바뀌어도 hash 가 흔들리지 않게 자체 매퍼다. */
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * 등록 명령 — 검토한 값에 초안 이미지를 붙인다. 이미지 원본을 상품 원본으로 옮길 수 없으면(형식 · 크기가 상품 상한 밖) 409 {@code PRODUCT_015} 다.
     *
     * @param reviewed 운영자가 검토한 등록 값 — 이미지는 비어 있다
     * @param altTexts 초안 이미지마다 하나(없으면 null), 같은 순서
     */
    public ProductCreateCommand commandOf(ProductCreateCommand reviewed, ProductDraft draft, List<String> altTexts) {
        List<ProductDraftImage> images = draft.images();
        List<ProductCreateCommand.Image> attached = IntStream.range(0, images.size())
            .mapToObj(index -> ProductCreateCommand.Image.managed(sourceOf(images.get(index).source()), imageTypeOf(images.get(index).imageType()),
                altTexts.get(index)))
            .toList();
        return new ProductCreateCommand(reviewed.name(), reviewed.summary(), reviewed.descriptionHtml(), reviewed.categoryId(), reviewed.categoryIds(),
            reviewed.saleStatus(), reviewed.visible(), reviewed.salePrice(), reviewed.listPrice(), reviewed.maxQuantityPerOrder(), reviewed.preorder(),
            reviewed.expectedShipDate(), reviewed.optionGroups(), reviewed.skus(), reviewed.createdByMemberId(), attached, reviewed.customOrder());
    }

    /** 요청 hash — 클래스 설명의 배열 모양. */
    public String requestHash(ProductCreateCommand reviewed, List<String> altTexts, Set<String> confirmedFacts) {
        ProductCreateCommand values = new ProductCreateCommand(reviewed.name(), reviewed.summary(), reviewed.descriptionHtml(), reviewed.categoryId(),
            reviewed.categoryIds(), reviewed.saleStatus(), reviewed.visible(), reviewed.salePrice(), reviewed.listPrice(), reviewed.maxQuantityPerOrder(),
            reviewed.preorder(), reviewed.expectedShipDate(), reviewed.optionGroups(), reviewed.skus(), 0L, List.of(), reviewed.customOrder());
        List<Object> document = new ArrayList<>();
        document.add(HASH_VERSION);
        document.add(values);
        document.add(altTexts);
        document.add(new TreeSet<>(confirmedFacts));
        return sha256(document);
    }

    /**
     * 기존 상품 적용 (#797) 의 요청 hash — {@code ["product-draft-apply-to-product/v1", 대상 상품, 보고 있던 버전, 상품명, 요약, 상세설명, 정렬한 확인 속성]}.
     * 접두어가 새 상품 적용과 달라, 새 상품으로 적용한 초안에 기존 상품 적용을 보내면 다른 요청(409)이다. 대상 상품이 다르면 역시 다른 요청이다.
     */
    public String requestHash(ProductDraftApplyToProductCommand command) {
        List<Object> document = new ArrayList<>();
        document.add(TO_PRODUCT_HASH_VERSION);
        document.add(command.productId());
        document.add(command.version());
        document.add(command.name());
        document.add(command.summary());
        document.add(command.descriptionHtml());
        document.add(new TreeSet<>(command.confirmedFacts()));
        return sha256(document);
    }

    private static String sha256(List<Object> document) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsString(document).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 을 쓸 수 없습니다.");
        }
    }

    private static ProductImageManagedSource sourceOf(ProductDraftImageSource source) {
        if (source == null) {
            throw new ProductException(ProductErrorCode.DRAFT_IMAGE_CHANGED);
        }
        try {
            ProductImageFormat format = ProductImageFormat.ofContentType(source.contentType())
                .orElseThrow(() -> new ProductException(ProductErrorCode.DRAFT_IMAGE_CHANGED));
            return new ProductImageManagedSource(source.key(), source.eTag(), source.length(), format);
        } catch (IllegalArgumentException exception) {
            throw new ProductException(ProductErrorCode.DRAFT_IMAGE_CHANGED, exception);
        }
    }

    private static ImageType imageTypeOf(ProductDraftImageType type) {
        return switch (type) {
            case THUMBNAIL -> ImageType.THUMBNAIL;
            case GALLERY -> ImageType.GALLERY;
        };
    }
}
