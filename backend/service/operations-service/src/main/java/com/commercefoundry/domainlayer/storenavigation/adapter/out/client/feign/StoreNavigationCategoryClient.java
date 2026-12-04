package com.commercefoundry.domainlayer.storenavigation.adapter.out.client.feign;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "${feign-client.target-services.product-service:product-service}", contextId = "storeNavigationCategoryClient",
    configuration = InternalFeignClientConfiguration.class)
public interface StoreNavigationCategoryClient {

    @GetMapping("/internal/v1/products/categories/existing")
    Response<List<String>> existingCategoryIds(@RequestParam("ids") List<Long> ids);
}
