package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.command.ProductImagesUpdateCommand;
import com.commercefoundry.domainlayer.product.application.info.ProductAdminDetailInfo;
import com.commercefoundry.domainlayer.product.application.port.out.ProductContentBlockRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductImageRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.ImageType;
import com.commercefoundry.domainlayer.product.domain.model.ProductImage;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class ProductImagesUpdateProcessor {
    private final ProductRepositoryPort productRepositoryPort;
    private final ProductImageRepositoryPort productImageRepositoryPort;
    private final ProductImagesPrepareProcessor productImagesPrepareProcessor;
    private final ProductAdminDetailProcessor productAdminDetailProcessor;
    private final ProductContentBlockRepositoryPort productContentBlockRepositoryPort;

    @Transactional(propagation = Propagation.MANDATORY)
    public ProductAdminDetailInfo update(ProductImagesUpdateCommand command, List<ProductImage> copied) {
        productRepositoryPort.bumpVersion(command.productId(), command.version());
        var existing = productImageRepositoryPort.findAllByProductId(command.productId());
        productImagesPrepareProcessor.validate(command, existing);
        var all = new ArrayList<ProductImage>();
        int nextCopy = 0;
        for (int index = 0; index < command.images().size(); index++) {
            var input = command.images().get(index);
            var source = input.imageId() == null ? copied.get(nextCopy++)
                : existing.stream().filter(i -> i.id() == input.imageId()).findFirst().orElseThrow();
            all.add(new ProductImage(source.id(), command.productId(), input.imageType(), source.url(), source.width(), source.height(),
                input.altText(), input.imageType() == ImageType.THUMBNAIL ? 0 : index + 1, null, source.storageKey()));
        }
        var retainedIds = command.images().stream().map(ProductImagesUpdateCommand.Image::imageId).filter(java.util.Objects::nonNull).toList();
        productImageRepositoryPort.replaceStillImages(command.productId(), existing, all, retainedIds);
        productContentBlockRepositoryPort.deleteImageReferences(command.productId(), leftGallery(existing, all));
        return productAdminDetailProcessor.getProduct(command.productId());
    }

    /**
     * 갤러리에서 빠진 이미지 — 지웠거나 대표로 바꾼 기존 갤러리 이미지. 콘텐츠 블록이 가리키던 참조를 같은 트랜잭션에서 지운다(블록은 남는다, #810).
     * 테이블 FK 를 두지 않는 스키마라 DB cascade 가 아니라 여기서 지운다. 영상은 이 편집이 건드리지 않아 대상이 아니다.
     */
    private static List<Long> leftGallery(List<ProductImage> existing, List<ProductImage> requested) {
        var galleryAfter = requested.stream().filter(image -> image.imageType() == ImageType.GALLERY).map(ProductImage::id)
            .collect(java.util.stream.Collectors.toSet());
        return existing.stream().filter(image -> image.imageType() == ImageType.GALLERY && !galleryAfter.contains(image.id()))
            .map(ProductImage::id).toList();
    }
}
