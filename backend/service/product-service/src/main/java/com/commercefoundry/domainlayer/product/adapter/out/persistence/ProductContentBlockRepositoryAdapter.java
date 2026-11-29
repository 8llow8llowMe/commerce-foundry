package com.commercefoundry.domainlayer.product.adapter.out.persistence;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductContentBlockEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductContentBlockImageEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductContentBlockImageRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductContentBlockRepository;
import com.commercefoundry.domainlayer.product.application.port.out.ProductContentBlockRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlock;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlockFit;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ProductContentBlockRepositoryAdapter implements ProductContentBlockRepositoryPort {

    private final ProductContentBlockRepository productContentBlockRepository;
    private final ProductContentBlockImageRepository productContentBlockImageRepository;
    private final SnowflakeIdGenerator snowflakeIdGenerator;

    @Override
    public List<ProductContentBlock> findAllByProductId(long productId) {
        List<ProductContentBlockEntity> blocks = productContentBlockRepository.findAllByProductIdOrderByDisplayOrderAscIdAsc(productId);
        if (blocks.isEmpty()) {
            return List.of();
        }
        Map<Long, List<Long>> imageIdsByBlockId = productContentBlockImageRepository
            .findAllByBlockIdInOrderByBlockIdAscDisplayOrderAsc(blocks.stream().map(ProductContentBlockEntity::getId).toList()).stream()
            .collect(Collectors.groupingBy(ProductContentBlockImageEntity::getBlockId,
                Collectors.mapping(ProductContentBlockImageEntity::getImageId, Collectors.toList())));
        return blocks.stream().map(block -> toDomain(block, imageIdsByBlockId.getOrDefault(block.getId(), List.of()))).toList();
    }

    @Override
    public void replaceAll(long productId, List<ProductContentBlock> blocks) {
        for (ProductContentBlock block : blocks) {
            if (block.productId() != productId) {
                throw new IllegalArgumentException("다른 상품의 콘텐츠 블록입니다: productId=" + productId + ", blockId=" + block.id());
            }
        }
        // 이미지 참조 → 블록 순서로 지운다. 지우는 문장이 먼저 실행되므로 새 행이 (product_id, display_order) 유일 키와 겹치지 않는다
        productContentBlockImageRepository.deleteAllByProductId(productId);
        productContentBlockRepository.deleteAllByProductId(productId);
        if (blocks.isEmpty()) {
            return;
        }
        productContentBlockRepository.saveAll(blocks.stream().map(ProductContentBlockRepositoryAdapter::toEntity).toList());
        List<ProductContentBlockImageEntity> references = new ArrayList<>();
        for (ProductContentBlock block : blocks) {
            for (int index = 0; index < block.imageIds().size(); index++) {
                references.add(ProductContentBlockImageEntity.builder()
                    .id(snowflakeIdGenerator.generateId()).blockId(block.id()).imageId(block.imageIds().get(index)).displayOrder(index + 1)
                    .build());
            }
        }
        productContentBlockImageRepository.saveAll(references);
        productContentBlockImageRepository.flush();
    }

    @Override
    public void deleteImageReferences(long productId, Collection<Long> imageIds) {
        if (imageIds.isEmpty()) {
            return;
        }
        productContentBlockImageRepository.deleteAllByProductIdAndImageIdIn(productId, imageIds);
    }

    private static ProductContentBlockEntity toEntity(ProductContentBlock block) {
        ProductContentBlockFit fit = block.fit();
        return ProductContentBlockEntity.builder()
            .id(block.id()).productId(block.productId()).blockType(block.type()).displayOrder(block.displayOrder())
            .title(block.title()).titleEn(block.titleEn()).bodyHtml(block.bodyHtml()).bodyHtmlEn(block.bodyHtmlEn())
            .fitModelHeightCm(fit == null ? null : fit.modelHeightCm()).fitWornSize(fit == null ? null : fit.wornSize())
            .fitNote(fit == null ? null : fit.note()).fitNoteEn(fit == null ? null : fit.noteEn())
            .build();
    }

    private static ProductContentBlock toDomain(ProductContentBlockEntity entity, List<Long> imageIds) {
        ProductContentBlockFit fit = entity.getBlockType().carriesFit()
            ? new ProductContentBlockFit(entity.getFitModelHeightCm(), entity.getFitWornSize(), entity.getFitNote(), entity.getFitNoteEn())
            : null;
        return new ProductContentBlock(entity.getId(), entity.getProductId(), entity.getBlockType(), entity.getDisplayOrder(),
            entity.getTitle(), entity.getTitleEn(), entity.getBodyHtml(), entity.getBodyHtmlEn(), fit, imageIds);
    }
}
