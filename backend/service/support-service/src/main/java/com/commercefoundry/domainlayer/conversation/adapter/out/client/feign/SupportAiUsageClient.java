package com.commercefoundry.domainlayer.conversation.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import tools.jackson.databind.JsonNode;

@FeignClient(name = "${feign-client.target-services.operations-service:operations-service}", contextId = "supportAiUsageClient",
    configuration = {InternalFeignClientConfiguration.class, SupportAiUsageFeignConfiguration.class})
public interface SupportAiUsageClient {

    @PostMapping("/internal/v1/ai-usage/reservations")
    JsonNode reserve(@RequestBody ReserveRequest request);

    @PostMapping("/internal/v1/ai-usage/reservations/{callId}/settlement")
    JsonNode settle(@PathVariable("callId") long callId, @RequestBody SettleRequest request);

    /** 원장의 예약 계량 항목. 소유 서비스는 operations가 서비스 토큰에서 정한다. */
    record ReserveRequest(String feature, Integer promptVersion, String callerRef, String requestedModel, int maxTokens,
                          long inputChars, int imageCount, boolean structured, String provider) {
    }

    /** 실측 토큰과 모델 응답의 기술 메타데이터. 원문이나 예외 메시지는 싣지 않는다. */
    record SettleRequest(String status, Long inputTokens, Long outputTokens, Long cacheCreationInputTokens,
                         Long cacheReadInputTokens, String model, String reason, Integer statusCode, String messageId, long elapsedMs) {
    }
}
