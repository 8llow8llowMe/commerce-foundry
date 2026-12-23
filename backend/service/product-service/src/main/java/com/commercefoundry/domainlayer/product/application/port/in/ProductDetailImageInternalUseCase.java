package com.commercefoundry.domainlayer.product.application.port.in;

import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.ProductDetailImageReplacementInternalResponse;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.ProductDetailImageSourcesInternalResponse;
import com.commercefoundry.domainlayer.product.application.command.ProductDetailImageReplacementCommand;

public interface ProductDetailImageInternalUseCase {

    ProductDetailImageSourcesInternalResponse getSources(long productId);

    ProductDetailImageReplacementInternalResponse replace(ProductDetailImageReplacementCommand command);
}
