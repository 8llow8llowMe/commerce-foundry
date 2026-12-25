package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import com.commercefoundry.global.properties.SalesReportProperties;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** 성공한 일별 집계 작업이 처리한 날짜 범위. 범위와 처리 일수가 맞는 결과만 근거로 쓴다. */
record SalesDailyAggregateResult(LocalDate fromDate, LocalDate toDate) {

    private static final Pattern DATE_FORMAT = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");

    static Optional<SalesDailyAggregateResult> read(ObjectMapper mapper, String resultJson) {
        if (resultJson == null) {
            return Optional.empty();
        }
        try {
            var result = mapper.readTree(resultJson);
            if (result == null || !result.isObject()) {
                return Optional.empty();
            }
            var count = result.path("processedDays");
            LocalDate from = parseDate(result.path("fromDate").stringValue(null));
            LocalDate to = parseDate(result.path("toDate").stringValue(null));
            if (from == null || to == null || !count.isIntegralNumber() || !count.canConvertToInt()) {
                return Optional.empty();
            }
            int processedDays = count.intValue();
            if (processedDays < 1 || processedDays > SalesReportProperties.MAX_RECOMPUTE_DAYS
                || ChronoUnit.DAYS.between(from, to) + 1 != processedDays) {
                return Optional.empty();
            }
            return Optional.of(new SalesDailyAggregateResult(from, to));
        } catch (JacksonException ignored) {
            return Optional.empty();
        }
    }

    Stream<LocalDate> dates() {
        return fromDate.datesUntil(toDate.plusDays(1));
    }

    static LocalDate parseDate(String value) {
        if (value == null || !DATE_FORMAT.matcher(value).matches()) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException exception) {
            return null;
        }
    }
}
