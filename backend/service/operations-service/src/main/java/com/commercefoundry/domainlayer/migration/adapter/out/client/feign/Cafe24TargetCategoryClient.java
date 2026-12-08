package com.commercefoundry.domainlayer.migration.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "${feign-client.target-services.product-service:product-service}", contextId = "cafe24TargetCategoryClient",
    configuration = InternalFeignClientConfiguration.class)
public interface Cafe24TargetCategoryClient {

    /** #599의 기존 operations-service 전용 조회. 숨김 카테고리도 포함한다. */
    @GetMapping("/internal/v1/products/categories/existing")
    ResponseEntity<byte[]> existingCategoryIds(@RequestParam("ids") List<Long> ids);
}
