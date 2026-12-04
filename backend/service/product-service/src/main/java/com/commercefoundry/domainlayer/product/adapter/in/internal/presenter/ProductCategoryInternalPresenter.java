package com.commercefoundry.domainlayer.product.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.item.ProductCategoryInternalItem;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.ProductCategoryInternalResponse;
import com.commercefoundry.domainlayer.product.application.info.ProductCategoryInternalInfo;
import java.util.List;
import org.springframework.stereotype.Component;

/** 내부 카테고리 응답. 식별자 {@code long → String} 변환만 한다. */
@Component
public class ProductCategoryInternalPresenter {

    public ProductCategoryInternalResponse toResponse(List<ProductCategoryInternalInfo> infos) {
        return ProductCategoryInternalResponse.builder()
            .products(infos.stream().map(this::toItem).toList())
            .build();
    }

    public List<String> categoryIds(List<Long> ids) {
        return ids.stream().map(String::valueOf).toList();
    }

    private ProductCategoryInternalItem toItem(ProductCategoryInternalInfo info) {
        return ProductCategoryInternalItem.builder()
            .productId(String.valueOf(info.productId()))
            .categoryId(String.valueOf(info.categoryId()))
            .categoryName(info.categoryName())
            .rootCategoryId(String.valueOf(info.rootCategoryId()))
            .rootCategoryName(info.rootCategoryName())
            .build();
    }
}
