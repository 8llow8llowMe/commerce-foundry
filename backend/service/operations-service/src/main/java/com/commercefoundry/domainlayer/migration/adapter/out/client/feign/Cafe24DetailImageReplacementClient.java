package com.commercefoundry.domainlayer.migration.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/** 조회와 제한 시간이 달라 클라이언트를 나눈다. 교체 한 번이 product-service 에서 DB 시간을 더해 최대 약 94초 걸린다. */
@FeignClient(name = "${feign-client.target-services.product-service:product-service}", contextId = "cafe24DetailImageReplacementClient",
    configuration = InternalFeignClientConfiguration.class)
public interface Cafe24DetailImageReplacementClient {

    /** #678 operations-service 전용 교체. 응답 본문은 계약과 대조할 때까지 바이트로 둔다. */
    @PostMapping(value = "/internal/v1/products/{productId}/detail-image-replacement", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<byte[]> replace(@PathVariable("productId") long productId, @RequestBody ReplacementRequest request);

    record ReplacementRequest(long version, List<ApprovedImage> approvals) {
    }

    record ApprovedImage(String sourceSha256, String storageKey) {

        @Override
        public String toString() {
            return "ApprovedImage[redacted]";
        }
    }
}
