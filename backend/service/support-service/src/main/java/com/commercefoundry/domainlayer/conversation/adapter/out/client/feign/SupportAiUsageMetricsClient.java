package com.commercefoundry.domainlayer.conversation.adapter.out.client.feign;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@FeignClient(name = "${feign-client.target-services.operations-service:operations-service}", contextId = "supportAiUsageMetricsClient",
    configuration = {InternalFeignClientConfiguration.class, SupportAiUsageFeignConfiguration.class})
public interface SupportAiUsageMetricsClient {

    @PostMapping("/internal/v1/ai-usage/support-faq/daily-costs/query")
    Response<Batch> read(@RequestBody Query query);

    record Query(List<Day> days) {
    }

    record Day(LocalDate calledDate, Instant asOf) {
    }

    record Batch(String zone, List<Day> days, List<Group> groups) {
    }

    record Group(
        LocalDate calledDate, String feature, String provider, String model, String costCurrency, Tokens measuredTokens,
        Long settledCostMicros, Long measuredCostMicros, Long estimatedSettledCostMicros, Long pendingEstimateMicros
    ) {
    }

    record Tokens(Long inputTokens, Long outputTokens, Long cacheCreationInputTokens, Long cacheReadInputTokens) {
    }
}
