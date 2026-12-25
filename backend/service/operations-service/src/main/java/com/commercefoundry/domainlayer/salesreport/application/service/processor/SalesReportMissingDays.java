package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * 저장 리포트에서 기록이 없는 날. 직전 기간은 리포트가 개수만 저장해 날짜를 알 수 없다.
 *
 * @param dates 리포트 기간에서 기록이 없는 날짜 (저장된 순서)
 */
public record SalesReportMissingDays(List<LocalDate> dates, long previousCount) {

    public SalesReportMissingDays {
        dates = List.copyOf(dates);
    }

    /** 날짜 형식 · 기간 · 중복 중 하나라도 맞지 않으면 읽지 않는다. */
    static Optional<SalesReportMissingDays> read(JsonNode root, SalesReportPeriod period) {
        JsonNode missingDates = root.path("missingDates");
        JsonNode previousCount = root.path("previousMissingDateCount");
        if (!missingDates.isArray() || !previousCount.isIntegralNumber() || !previousCount.canConvertToLong() || previousCount.longValue() < 0) {
            return Optional.empty();
        }
        Set<LocalDate> dates = new LinkedHashSet<>();
        for (JsonNode node : missingDates) {
            LocalDate date = SalesDailyAggregateResult.parseDate(node.stringValue(null));
            if (date == null || date.isBefore(period.startDate()) || date.isAfter(period.endDate()) || !dates.add(date)) {
                return Optional.empty();
            }
        }
        return Optional.of(new SalesReportMissingDays(List.copyOf(dates), previousCount.longValue()));
    }

    boolean isEmpty() {
        return dates.isEmpty() && previousCount == 0;
    }
}
