package com.commercefoundry.domainlayer.notification.adapter.out.client.feign;

import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import java.time.Instant;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import tools.jackson.databind.JsonNode;

/**
 * support 장기 미수락 상담 관측(#471 PR-2b). 응답은 원문 JSON 으로 받아 support 클래스가 서킷 밖에서 필요한 칸만 엄격히 읽는다.
 * 커서 두 값은 함께 주거나 함께 뺀다 — {@code null} 이면 쿼리에서 빠진다. {@code Instant} 는 기본 포매터가 ISO-8601 UTC 로 쓴다({@code coding-conventions.md} §10).
 */
@FeignClient(name = "${feign-client.target-services.support-service:support-service}", contextId = "csHandoffWaitingObservationClient",
    configuration = InternalFeignClientConfiguration.class)
public interface CsHandoffWaitingObservationClient {
    @GetMapping("/internal/v1/support/handoff-observations")
    JsonNode observe(@RequestParam("minWaitMinutes") int minWaitMinutes, @RequestParam("size") int size,
                     @RequestParam(value = "afterHandoffRequestedAt", required = false) Instant afterHandoffRequestedAt,
                     @RequestParam(value = "afterConversationId", required = false) String afterConversationId);
}
