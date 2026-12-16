package com.commercefoundry.domainlayer.conversation.adapter.out.client.feign;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** operations 상담 AI 호출일별 분류 건수 (#472). 비용 원장 클라이언트와 같은 대상 · 타임아웃 · 재시도 없음 설정을 쓴다. */
@FeignClient(name = "${feign-client.target-services.operations-service:operations-service}", contextId = "supportAiFailureMetricsClient",
    configuration = {InternalFeignClientConfiguration.class, SupportAiUsageFeignConfiguration.class})
public interface SupportAiFailureMetricsClient {

    @GetMapping("/internal/v1/ai-usage/support-faq/daily-failures")
    Response<Window> read(
        @RequestParam("from") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
        @RequestParam("to") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
        // Instant 에 ISO.DATE_TIME 을 달면 시간대 없는 값이라 문자열화가 실패한다(ConversionFailedException). 기본 InstantFormatter 가 ISO-8601 UTC 로 쓴다.
        @RequestParam("asOf") Instant asOf
    );

    record Window(LocalDate from, LocalDate to, String zone, Instant asOf, List<Day> days) {
    }

    // 누락을 0으로 읽지 않도록 건수를 래퍼로 받아 어댑터가 검증한다.
    record Day(
        LocalDate calledDate, Long completedCount, Long unusableCount, Long failedCount, Long timeoutCount,
        Long pendingCount, Long notSentCount, Long abandonedCount
    ) {
    }
}
