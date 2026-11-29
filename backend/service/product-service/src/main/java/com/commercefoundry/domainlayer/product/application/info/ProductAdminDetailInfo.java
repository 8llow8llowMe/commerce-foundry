package com.commercefoundry.domainlayer.product.application.info;

import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.domain.model.OptionGroup;
import com.commercefoundry.domainlayer.product.domain.model.OptionValue;
import com.commercefoundry.domainlayer.product.domain.model.Sku;
import com.commercefoundry.domainlayer.product.domain.model.ProductImage;
import com.commercefoundry.domainlayer.product.domain.model.CustomOrderField;
import java.util.List;

/**
 * 편집용 저장 스냅숏. 고객 노출 필터나 기능 플래그를 적용하지 않는다.
 *
 * @param contentBlocks 상세 콘텐츠 블록(#810) — 노출 순서대로, 두 언어 모두
 */
public record ProductAdminDetailInfo(
    Product product, List<Long> categoryIds, List<OptionGroup> optionGroups, List<OptionValue> optionValues,
    List<Sku> skus, List<ProductImage> images, List<CustomOrderField> customOrderFields, List<ProductContentBlockAdminInfo> contentBlocks
) {
    public ProductAdminDetailInfo {
        categoryIds = List.copyOf(categoryIds);
        optionGroups = List.copyOf(optionGroups);
        optionValues = List.copyOf(optionValues);
        skus = List.copyOf(skus);
        images = List.copyOf(images);
        customOrderFields = List.copyOf(customOrderFields);
        contentBlocks = List.copyOf(contentBlocks);
    }

    /** 콘텐츠 블록이 없는 스냅숏. */
    public ProductAdminDetailInfo(
        Product product, List<Long> categoryIds, List<OptionGroup> optionGroups, List<OptionValue> optionValues,
        List<Sku> skus, List<ProductImage> images, List<CustomOrderField> customOrderFields
    ) {
        this(product, categoryIds, optionGroups, optionValues, skus, images, customOrderFields, List.of());
    }
}
