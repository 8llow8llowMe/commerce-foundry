package com.commercefoundry.domainlayer.conversation.adapter.out.client;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient.Batch;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient.Day;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient.Query;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationAiUsagePort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage.Group;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage.Tokens;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class ConversationAiUsageClientAdapter implements ConversationAiUsagePort {

    private final SupportAiUsageMetricsClient client;
    private final CircuitBreaker circuitBreaker;

    public ConversationAiUsageClientAdapter(SupportAiUsageMetricsClient client, CircuitBreakerRegistry circuits) {
        this.client = client;
        this.circuitBreaker = circuits.circuitBreaker("operations-ai-usage-read");
    }

    @Override
    public Optional<Map<LocalDate, List<Group>>> read(Map<LocalDate, Instant> cutoffs) {
        var requestedDays = cutoffs.entrySet().stream().sorted(Map.Entry.comparingByKey())
            .map(entry -> new Day(entry.getKey(), entry.getValue())).toList();
        try {
            var observed = circuitBreaker.executeSupplier(() -> validateAndMap(client.read(new Query(requestedDays)), requestedDays)
                .orElseThrow(() -> new IllegalStateException("Invalid daily AI usage response")));
            return Optional.of(observed);
        } catch (RuntimeException exception) {
            // 서비스 토큰 발급, 전송, 응답 검증은 모두 비용 관측 의존성에 속한다.
            log.warn("Support AI usage ledger read failed. causeType={}", exception.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private static Optional<Map<LocalDate, List<Group>>> validateAndMap(Response<Batch> response, List<Day> requestedDays) {
        if (response == null || response.dataHeader() == null || !response.dataHeader().success()) {
            return Optional.empty();
        }

        Batch batch = response.dataBody();
        if (batch == null || !"Asia/Seoul".equals(batch.zone()) || batch.groups() == null || batch.days() == null
            || batch.days().stream().anyMatch(day -> day == null || day.calledDate() == null)
            || !requestedDays.equals(batch.days().stream().sorted(Comparator.comparing(Day::calledDate)).toList())) {
            return Optional.empty();
        }

        var days = new HashMap<LocalDate, List<Group>>();
        var keys = new HashSet<GroupKey>();
        requestedDays.forEach(day -> days.put(day.calledDate(), new ArrayList<>()));
        for (var row : batch.groups()) {
            if (row == null || !days.containsKey(row.calledDate()) || !"support-faq".equals(row.feature())
                || !"USD".equals(row.costCurrency()) || row.model() == null || row.model().isBlank() || invalidAmounts(row)
                || !keys.add(new GroupKey(row.calledDate(), row.feature(), row.provider(), row.model(), row.costCurrency()))) {
                return Optional.empty();
            }
            var measured = row.measuredTokens();
            if (measured != null && Stream.of(measured.inputTokens(), measured.outputTokens(),
                measured.cacheCreationInputTokens(), measured.cacheReadInputTokens()).anyMatch(value -> value == null || value < 0)) {
                return Optional.empty();
            }
            Tokens tokens = measured == null ? null : new Tokens(measured.inputTokens(), measured.outputTokens(),
                measured.cacheCreationInputTokens(), measured.cacheReadInputTokens());
            days.get(row.calledDate()).add(new Group(row.feature(), row.provider(), row.model(), row.costCurrency(), tokens,
                row.settledCostMicros(), row.measuredCostMicros(), row.estimatedSettledCostMicros(), row.pendingEstimateMicros()));
        }
        days.replaceAll((date, groups) -> List.copyOf(groups));
        return Optional.of(Map.copyOf(days));
    }

    private static boolean invalidAmounts(SupportAiUsageMetricsClient.Group row) {
        return (row.settledCostMicros() == null && row.pendingEstimateMicros() == null)
            || Stream.of(row.settledCostMicros(), row.measuredCostMicros(), row.estimatedSettledCostMicros(), row.pendingEstimateMicros())
                .anyMatch(value -> value != null && value < 0);
    }

    private record GroupKey(LocalDate date, String feature, String provider, String model, String currency) {
    }
}
