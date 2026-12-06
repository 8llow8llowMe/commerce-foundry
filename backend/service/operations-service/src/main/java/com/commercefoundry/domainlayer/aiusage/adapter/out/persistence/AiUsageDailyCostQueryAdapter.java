package com.commercefoundry.domainlayer.aiusage.adapter.out.persistence;

import com.commercefoundry.domainlayer.aiusage.adapter.out.persistence.repository.AiUsageDailyCostReadRepository;
import com.commercefoundry.domainlayer.aiusage.adapter.out.persistence.repository.AiUsageDailyCostReadRepository.CostRow;
import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageDailyCostQueryPort;
import com.commercefoundry.domainlayer.aiusage.application.port.out.query.AiUsageDailyCostQueryResult;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiTokenUsage;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageStatus;
import com.commercefoundry.global.properties.AiUsageProperties;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class AiUsageDailyCostQueryAdapter implements AiUsageDailyCostQueryPort {

    private static final String SUPPORT_FAQ = "support-faq";
    private static final String SUPPORT_SERVICE = "support-service";
    private static final Comparator<DayKey> GROUP_ORDER = Comparator.comparing(DayKey::calledDate)
        .thenComparing(DayKey::provider, Comparator.nullsFirst(Comparator.naturalOrder()))
        .thenComparing(DayKey::model)
        .thenComparing(DayKey::costCurrency);

    private final AiUsageDailyCostReadRepository repository;
    private final AiUsageProperties properties;

    @Override
    @Transactional(readOnly = true)
    public List<AiUsageDailyCostQueryResult> readSupportFaq(LocalDate from, LocalDate to, Instant asOf) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(asOf, "asOf");
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("비용 조회 시작일은 종료일보다 앞서야 합니다.");
        }

        ZoneId zone = properties.budget().zone();
        Instant lower = from.atStartOfDay(zone).toInstant();
        Instant upper = to.atStartOfDay(zone).toInstant();
        if (asOf.isBefore(upper)) {
            // PostgreSQL의 마이크로초 저장 단위에서 배타 경계를 보존한다.
            Instant truncated = asOf.truncatedTo(ChronoUnit.MICROS);
            upper = truncated.equals(asOf) ? asOf : truncated.plus(1, ChronoUnit.MICROS);
        }
        if (!lower.isBefore(upper)) {
            return List.of();
        }

        Map<DayKey, Totals> groups = new TreeMap<>(GROUP_ORDER);
        try (var rows = repository.streamCostRows(lower, upper, SUPPORT_FAQ, SUPPORT_SERVICE)) {
            rows.forEach(row -> {
                boolean settled = row.getSettledAt() != null && row.getSettledAt().isBefore(asOf);
                String model = settled && row.getModel() != null ? row.getModel() : row.getRequestedModel();
                DayKey key = new DayKey(row.getCalledAt().atZone(zone).toLocalDate(), row.getProvider(), model, row.getCostCurrency());
                groups.computeIfAbsent(key, ignored -> new Totals()).add(row, settled);
            });
        }
        return groups.entrySet().stream().map(entry -> entry.getValue().toResult(entry.getKey())).toList();
    }

    private record DayKey(LocalDate calledDate, String provider, String model, String costCurrency) {
    }

    private static final class Totals {
        private AiTokenUsage measuredTokens;
        private Long settledCost;
        private Long measuredCost;
        private Long estimatedSettledCost;
        private Long pendingEstimate;

        private void add(CostRow row, boolean settled) {
            if (!settled) {
                pendingEstimate = sum(pendingEstimate, row.getEstimateCostMicros());
                return;
            }
            long cost = row.getCostMicros();
            settledCost = sum(settledCost, cost);
            if (row.getStatus().chargesActualUsage()) {
                measuredCost = sum(measuredCost, cost);
                AiTokenUsage previous = measuredTokens == null ? AiTokenUsage.ZERO : measuredTokens;
                measuredTokens = new AiTokenUsage(
                    Math.addExact(previous.inputTokens(), row.getInputTokens()),
                    Math.addExact(previous.outputTokens(), row.getOutputTokens()),
                    Math.addExact(previous.cacheCreationInputTokens(), row.getCacheCreationInputTokens()),
                    Math.addExact(previous.cacheReadInputTokens(), row.getCacheReadInputTokens()));
            } else if (row.getStatus() == AiUsageStatus.TIMEOUT || row.getStatus() == AiUsageStatus.ABANDONED) {
                estimatedSettledCost = sum(estimatedSettledCost, cost);
            }
        }

        private static long sum(Long previous, long amount) {
            return previous == null ? amount : Math.addExact(previous, amount);
        }

        private AiUsageDailyCostQueryResult toResult(DayKey key) {
            return new AiUsageDailyCostQueryResult(key.calledDate(), SUPPORT_FAQ, key.provider(), key.model(), key.costCurrency(),
                measuredTokens, settledCost, measuredCost, estimatedSettledCost, pendingEstimate);
        }
    }
}
