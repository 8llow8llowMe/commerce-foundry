package com.commercefoundry.domainlayer.product.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.item.ProductDetailImageSourceInternalItem;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.ProductDetailImageReplacementInternalResponse;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.ProductDetailImageSourcesInternalResponse;
import com.commercefoundry.domainlayer.product.application.info.ProductDetailImageReplacementInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductDetailImageSourcesInfo;
import org.springframework.stereotype.Component;

@Component
public class ProductDetailImageInternalPresenter {

    public ProductDetailImageSourcesInternalResponse toResponse(ProductDetailImageSourcesInfo info) {
        return ProductDetailImageSourcesInternalResponse.builder()
            .productId(String.valueOf(info.productId()))
            .version(info.version())
            .sources(info.sources().stream().map(ProductDetailImageInternalPresenter::toItem).toList())
            .unresolvedReferences(info.unresolvedReferences())
            .truncated(info.truncated())
            .build();
    }

    public ProductDetailImageReplacementInternalResponse toResponse(ProductDetailImageReplacementInfo info) {
        return ProductDetailImageReplacementInternalResponse.builder()
            .productId(String.valueOf(info.productId()))
            .version(info.version())
            .replacedReferences(info.replacedReferences())
            .replacedImages(info.replacedImages())
            .unresolvedReferences(info.unresolvedReferences())
            .unconfirmedReferences(info.unconfirmedReferences())
            .sanitized(info.sanitized())
            .build();
    }

    private static ProductDetailImageSourceInternalItem toItem(ProductDetailImageSourcesInfo.Source source) {
        return ProductDetailImageSourceInternalItem.builder().sourceSha256(source.sourceSha256()).source(source.source()).build();
    }
}
