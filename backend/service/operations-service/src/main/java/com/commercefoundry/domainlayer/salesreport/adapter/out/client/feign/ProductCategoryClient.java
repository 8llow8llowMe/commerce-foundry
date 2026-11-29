package com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto.ProductCategoryInternalResponse;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** product 상품 대표 · 최상위 카테고리 벌크 조회 (#220 PR2). 한 번에 아이디 100개 이하. 서킷 {@code product-service}. */
@FeignClient(name = "${feign-client.target-services.product-service:product-service}", contextId = "productCategoryClient",
    configuration = InternalFeignClientConfiguration.class)
public interface ProductCategoryClient {

    @GetMapping("/internal/v1/products/categories")
    Response<ProductCategoryInternalResponse> getCategories(@RequestParam("ids") List<Long> ids);
}
