package com.commercefoundry.domainlayer.migration.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(name = "${feign-client.target-services.product-service:product-service}", contextId = "cafe24DetailImageSourceClient",
    configuration = InternalFeignClientConfiguration.class)
public interface Cafe24DetailImageSourceClient {

    /** #678 operations-service 전용 조회. 응답 본문은 계약과 대조할 때까지 바이트로 둔다. */
    @GetMapping("/internal/v1/products/{productId}/detail-image-sources")
    ResponseEntity<byte[]> detailImageSources(@PathVariable("productId") long productId);
}
