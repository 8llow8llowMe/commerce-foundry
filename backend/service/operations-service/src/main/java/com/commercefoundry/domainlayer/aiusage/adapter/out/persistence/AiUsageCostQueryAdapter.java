package com.commercefoundry.domainlayer.aiusage.adapter.out.persistence;

import com.commercefoundry.domainlayer.aiusage.adapter.out.persistence.repository.AiUsageCostReadRepository;
import com.commercefoundry.domainlayer.aiusage.adapter.out.persistence.repository.AiUsageCostReadRepository.CostRow;
import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageDailyCostQueryPort;
import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageMonthlyCostQueryPort;
import com.commercefoundry.domainlayer.aiusage.application.port.out.SupportFaqFailureObservationPort;
import com.commercefoundry.domainlayer.aiusage.application.port.out.query.AiUsageDailyCostQueryResult;
import com.commercefoundry.domainlayer.aiusage.application.port.out.query.AiUsageMonthlyCostQueryResult;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiTokenUsage;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageStatus;
import com.commercefoundry.domainlayer.aiusage.domain.model.SupportFaqDailyFailureObservation;
import com.commercefoundry.domainlayer.aiusage.domain.model.SupportFaqFailureObservation;
import com.commercefoundry.global.properties.AiUsageProperties;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class AiUsageCostQueryAdapter implements AiUsageDailyCostQueryPort, AiUsageMonthlyCostQueryPort, SupportFaqFailureObservationPort {

    private static final String SUPPORT_FAQ = "support-faq";
    private static final String SUPPORT_SERVICE = "support-service";
    private static final Comparator<CostKey> GROUP_ORDER =
        Comparator.comparing(CostKey::provider, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(CostKey::model)
            .thenComparing(CostKey::costCurrency);

    private final AiUsageCostReadRepository repository;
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

        return readDaily(from, to, asOf, ignored -> asOf);
    }

    @Override
    @Transactional(readOnly = true)
    public List<AiUsageDailyCostQueryResult> readSupportFaqByDay(Map<LocalDate, Instant> cutoffs) {
        if (cutoffs.isEmpty()) {
            return List.of();
        }
        LocalDate from = cutoffs.keySet().stream().min(Comparator.naturalOrder()).orElseThrow();
        LocalDate to = cutoffs.keySet().stream().max(Comparator.naturalOrder()).orElseThrow().plusDays(1);
        Instant latestCutoff = cutoffs.values().stream().max(Comparator.naturalOrder()).orElseThrow();
        return readDaily(from, to, latestCutoff, cutoffs::get);
    }

    private List<AiUsageDailyCostQueryResult> readDaily(
        LocalDate from, LocalDate to, Instant latestCutoff, Function<LocalDate, Instant> cutoffByDate
    ) {
        ZoneId zone = properties.budget().zone();
        Instant lower = from.atStartOfDay(zone).toInstant();
        Instant upper = to.atStartOfDay(zone).toInstant();
        if (latestCutoff.isBefore(upper)) {
            upper = ceilToMicros(latestCutoff);
        }
        if (!lower.isBefore(upper)) {
            return List.of();
        }

        Map<LocalDate, Map<CostKey, Totals>> days = new TreeMap<>();
        try (var rows = repository.streamDailyCostRows(lower, upper, SUPPORT_FAQ, SUPPORT_SERVICE)) {
            rows.forEach(row -> {
                LocalDate date = row.getCalledAt().atZone(zone).toLocalDate();
                Instant cutoff = cutoffByDate.apply(date);
                if (cutoff != null && row.getCalledAt().isBefore(cutoff)) {
                    collect(days.computeIfAbsent(date, ignored -> new TreeMap<>(GROUP_ORDER)), row, cutoff);
                }
            });
        }
        return days.entrySet().stream()
            .flatMap(day -> day.getValue().entrySet().stream()
                .map(group -> group.getValue().toDailyResult(day.getKey(), group.getKey())))
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<AiUsageMonthlyCostQueryResult> readSupportFaq(YearMonth period, Instant asOf) {
        String storedPeriod = Objects.requireNonNull(period, "period").toString();
        Objects.requireNonNull(asOf, "asOf");
        if (storedPeriod.length() != 7) {
            throw new IllegalArgumentException("비용 조회 월은 YYYY-MM 형식이어야 합니다.");
        }

        Map<CostKey, Totals> groups = new TreeMap<>(GROUP_ORDER);
        try (var rows = repository.streamMonthlyCostRows(storedPeriod, ceilToMicros(asOf), SUPPORT_FAQ, SUPPORT_SERVICE)) {
            rows.forEach(row -> collect(groups, row, asOf));
        }
        return groups.entrySet().stream()
            .map(group -> group.getValue().toMonthlyResult(period, group.getKey()))
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public SupportFaqFailureObservation readSupportFaqFailures(Instant from, Instant to, Instant asOf) {
        var tally = new FailureTally();
        for (var counts : repository.countByStatus(from, to, ceilToMicros(asOf), SUPPORT_FAQ, SUPPORT_SERVICE)) {
            tally.add(counts.getStatus(), counts.getSettledCount(), counts.getRecordedCount() - counts.getSettledCount());
        }
        return tally.toObservation();
    }

    @Override
    @Transactional(readOnly = true)
    public List<SupportFaqDailyFailureObservation> readSupportFaqDailyFailures(LocalDate from, LocalDate to, Instant asOf) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(asOf, "asOf");
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("실패 관측 시작일은 종료일보다 앞서야 합니다.");
        }

        // 기간 조회(countByStatus)와 같은 대상 · 같은 정산 판정을 호출일로만 나눈다 — 일별 합이 기간 조회와 같다.
        ZoneId zone = properties.budget().zone();
        Instant cutoff = ceilToMicros(asOf);
        Map<LocalDate, FailureTally> days = new TreeMap<>();
        from.datesUntil(to).forEach(date -> days.put(date, new FailureTally()));
        Instant lower = from.atStartOfDay(zone).toInstant();
        Instant upper = to.atStartOfDay(zone).toInstant();
        try (var rows = repository.streamOutcomeRows(lower, upper, cutoff, SUPPORT_FAQ, SUPPORT_SERVICE)) {
            rows.forEach(row -> {
                boolean settled = row.getSettledAt() != null && row.getSettledAt().isBefore(cutoff);
                days.get(row.getCalledAt().atZone(zone).toLocalDate()).add(row.getStatus(), settled ? 1 : 0, settled ? 0 : 1);
            });
        }
        return days.entrySet().stream()
            .map(day -> new SupportFaqDailyFailureObservation(day.getKey(), day.getValue().toObservation()))
            .toList();
    }

    private static Instant ceilToMicros(Instant cutoff) {
        // PostgreSQL의 마이크로초 저장 단위에서 배타 경계를 보존한다.
        Instant truncated = cutoff.truncatedTo(ChronoUnit.MICROS);
        return truncated.equals(cutoff) ? cutoff : truncated.plus(1, ChronoUnit.MICROS);
    }

    private static void collect(Map<CostKey, Totals> groups, CostRow row, Instant asOf) {
        Instant settledAt = row.getSettledAt();
        boolean settled = settledAt != null && settledAt.isBefore(asOf);
        String model = settled && row.getModel() != null ? row.getModel() : row.getRequestedModel();
        CostKey key = new CostKey(row.getProvider(), model, row.getCostCurrency());
        groups.computeIfAbsent(key, ignored -> new Totals()).add(row, settled);
    }

    private record CostKey(String provider, String model, String costCurrency) {
    }

    /** 정산 컷오프 전에 끝난 행은 그 상태로, 아직 정산이 관측되지 않은 행은 PENDING 으로 센다. */
    private static final class FailureTally {
        private final Map<AiUsageStatus, Long> settled = new EnumMap<>(AiUsageStatus.class);
        private long pending;

        private void add(AiUsageStatus status, long settledCount, long pendingCount) {
            settled.merge(status, settledCount, Math::addExact);
            pending = Math.addExact(pending, pendingCount);
        }

        private SupportFaqFailureObservation toObservation() {
            return new SupportFaqFailureObservation(
                settled.getOrDefault(AiUsageStatus.COMPLETED, 0L), settled.getOrDefault(AiUsageStatus.UNUSABLE, 0L),
                settled.getOrDefault(AiUsageStatus.FAILED, 0L), settled.getOrDefault(AiUsageStatus.TIMEOUT, 0L),
                settled.getOrDefault(AiUsageStatus.NOT_SENT, 0L), pending, settled.getOrDefault(AiUsageStatus.ABANDONED, 0L));
        }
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

        private AiUsageDailyCostQueryResult toDailyResult(LocalDate date, CostKey key) {
            return new AiUsageDailyCostQueryResult(date, SUPPORT_FAQ, key.provider(), key.model(), key.costCurrency(),
                measuredTokens, settledCost, measuredCost, estimatedSettledCost, pendingEstimate);
        }

        private AiUsageMonthlyCostQueryResult toMonthlyResult(YearMonth period, CostKey key) {
            return new AiUsageMonthlyCostQueryResult(period, SUPPORT_FAQ, key.provider(), key.model(), key.costCurrency(),
                measuredTokens, settledCost, measuredCost, estimatedSettledCost, pendingEstimate);
        }
    }
}
