package com.commercefoundry.domainlayer.conversation.adapter.out.client;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiFailureMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiFailureMetricsClient.Day;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiFailureMetricsClient.Window;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationAiFailurePort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiCallOutcomes;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class ConversationAiFailureClientAdapter implements ConversationAiFailurePort {

    private static final String DAILY_ZONE = "Asia/Seoul";

    private final SupportAiFailureMetricsClient client;
    private final CircuitBreaker circuitBreaker;

    /**
     * 비용 조회 서킷({@code operations-ai-usage-read})과 나눈다 — 같은 원장이지만 새 엔드포인트의 배포 순서(support 먼저 배포 → 404)나 계약 위반이
     * 기존 비용 표시까지 막지 않게 한다.
     */
    public ConversationAiFailureClientAdapter(SupportAiFailureMetricsClient client, CircuitBreakerRegistry circuits) {
        this.client = client;
        this.circuitBreaker = circuits.circuitBreaker("operations-ai-failure-read");
    }

    @Override
    public Optional<Map<LocalDate, ConversationAiCallOutcomes>> read(LocalDate from, LocalDate to, Instant asOf) {
        try {
            var observed = circuitBreaker.executeSupplier(() -> validateAndMap(client.read(from, to, asOf), from, to, asOf)
                .orElseThrow(() -> new IllegalStateException("Invalid daily AI failure response")));
            return Optional.of(observed);
        } catch (RuntimeException exception) {
            // 서비스 토큰 발급, 전송, 응답 검증은 모두 실패 관측 의존성에 속한다. 원격 본문이 든 메시지는 남기지 않는다.
            log.warn("Support AI failure ledger read failed. causeType={}", exception.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private static Optional<Map<LocalDate, ConversationAiCallOutcomes>> validateAndMap(
        Response<Window> response, LocalDate from, LocalDate to, Instant asOf
    ) {
        if (response == null || response.dataHeader() == null || !response.dataHeader().success()) {
            return Optional.empty();
        }

        Window window = response.dataBody();
        if (window == null || !DAILY_ZONE.equals(window.zone()) || !from.equals(window.from()) || !to.equals(window.to())
            || !asOf.equals(window.asOf()) || window.days() == null) {
            return Optional.empty();
        }

        List<LocalDate> expected = from.datesUntil(to).toList();
        if (window.days().size() != expected.size()) {
            return Optional.empty();
        }
        var days = new LinkedHashMap<LocalDate, ConversationAiCallOutcomes>();
        for (int index = 0; index < expected.size(); index++) {
            Day day = window.days().get(index);
            if (day == null || !expected.get(index).equals(day.calledDate()) || invalidCounts(day)) {
                return Optional.empty();
            }
            try {
                days.put(day.calledDate(), new ConversationAiCallOutcomes(day.completedCount(), day.unusableCount(), day.failedCount(),
                    day.timeoutCount(), day.pendingCount(), day.notSentCount(), day.abandonedCount()));
            } catch (ArithmeticException overflow) {
                return Optional.empty();
            }
        }
        return Optional.of(Map.copyOf(days));
    }

    private static boolean invalidCounts(Day day) {
        return Stream.of(day.completedCount(), day.unusableCount(), day.failedCount(), day.timeoutCount(), day.pendingCount(),
            day.notSentCount(), day.abandonedCount()).anyMatch(count -> Objects.isNull(count) || count < 0);
    }
}
