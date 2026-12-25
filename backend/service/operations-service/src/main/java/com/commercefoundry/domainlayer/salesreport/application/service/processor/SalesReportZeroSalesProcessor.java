package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobSystemCompletion;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportZeroSales;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.SalesReportProperties;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** 기록이 없는 날이 집계 전인지, 집계가 끝난 매출 0인지 성공한 일별 집계 작업으로 가린다. */
@Component
@RequiredArgsConstructor
public class SalesReportZeroSalesProcessor {

    private final SalesReportProperties properties;
    private final ObjectMapper mapper;

    /**
     * 작업 이력으로 확인할 기록이 없는 날. 확인할 날이 없으면 빈 값이다.
     * 리포트가 리포트 작업의 시작보다 먼저 만들어졌으면 앞선 시도의 스냅숏이라 일별 행을 읽은 시점을 알 수 없다 — 확인하지 않는다.
     */
    public Optional<SalesReportMissingDays> findUnexplainedDays(SalesReport report, Instant reportJobStartedAt) {
        if (reportJobStartedAt == null || report.generatedAt().isBefore(reportJobStartedAt)) {
            return Optional.empty();
        }
        try {
            return SalesReportMissingDays.read(mapper.readTree(report.resultJson()), report.period()).filter(missing -> !missing.isEmpty());
        } catch (JacksonException ignored) {
            return Optional.empty();
        }
    }

    /** @param completions 리포트 작업이 시작하기 전에 끝난 일별 집계. 뒤에 끝난 집계는 이 리포트의 빈 날을 설명하지 못한다 */
    public SalesReportZeroSales confirm(SalesReportPeriod period, SalesReportMissingDays missing, List<JobSystemCompletion> completions) {
        Set<LocalDate> aggregated = new HashSet<>();
        for (JobSystemCompletion completion : completions) {
            SalesDailyAggregateResult.read(mapper, completion.resultJson()).ifPresent(result -> result.dates()
                .filter(date -> startedAfterDayEnded(completion.startedAt(), date))
                .forEach(aggregated::add));
        }
        List<LocalDate> dates = aggregated.containsAll(missing.dates()) ? missing.dates() : List.of();
        boolean previousPeriodConfirmed = missing.previousCount() > 0 && aggregated.containsAll(period.previous().dates());
        return new SalesReportZeroSales(dates, previousPeriodConfirmed);
    }

    /** 집계 작업은 오늘 날짜도 받는다. 하루가 끝나기 전에 읽은 0은 그날의 매출 0이 아니다. */
    private boolean startedAfterDayEnded(Instant startedAt, LocalDate date) {
        return startedAt != null && !startedAt.isBefore(date.plusDays(1).atStartOfDay(properties.zone()).toInstant());
    }
}
