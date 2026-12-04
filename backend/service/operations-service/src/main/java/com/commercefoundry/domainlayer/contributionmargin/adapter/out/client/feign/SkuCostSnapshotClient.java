package com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import java.time.Instant;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import tools.jackson.databind.JsonNode;

@FeignClient(name = "${feign-client.target-services.product-service:product-service}", contextId = "contributionMarginSkuCostClient",
    configuration = InternalFeignClientConfiguration.class)
public interface SkuCostSnapshotClient {

    @PostMapping("/internal/v1/sku-costs/query")
    Response<Snapshot> query(@RequestBody Query query);

    record Query(List<Point> items) {
    }

    record Point(long skuId, Instant at) {
    }

    record Snapshot(List<Row> items) {
    }

    record Row(String skuId, Instant at, List<CostItem> costs) {
    }

    record CostItem(Code costType, Amount amount, Instant effectiveFrom, Instant recordedAt) {
    }

    record Code(String code) {
    }

    record Amount(JsonNode amount, String currency) {
    }
}
