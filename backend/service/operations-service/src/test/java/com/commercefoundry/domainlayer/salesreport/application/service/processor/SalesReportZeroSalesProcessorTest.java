package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.job.domain.model.JobSystemCompletion;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportZeroSales;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.SalesReportProperties;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class SalesReportZeroSalesProcessorTest {

    private static final SalesReportPeriod WEEK = SalesReportPeriod.containing(SalesReportPeriod.Type.WEEKLY, LocalDate.of(2026, 11, 25));
    private static final LocalDate WEDNESDAY = LocalDate.of(2026, 11, 25);
    /** 매장 시간대(서울) 2026-11-30 07:30. */
    private static final Instant REPORT_STARTED_AT = Instant.parse("2026-11-29T22:30:00Z");
    private static final Instant AFTER_WEEK = Instant.parse("2026-11-29T21:00:00Z");

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final SalesReportZeroSalesProcessor processor =
        new SalesReportZeroSalesProcessor(new SalesReportProperties(true, ZoneId.of("Asia/Seoul"), null, true), mapper);

    @Test
    @DisplayName("리포트가 이번 리포트 작업의 시작 이후에 만들어졌을 때만 작업 이력으로 확인한다")
    void requiresTheReportToBeReadByTheRecordedAttempt() {
        var report = report("[\"2026-11-25\"]", "0", REPORT_STARTED_AT);

        assertThat(processor.findUnexplainedDays(report, REPORT_STARTED_AT)).contains(missing(0, WEDNESDAY));
        assertThat(processor.findUnexplainedDays(report, REPORT_STARTED_AT.plusMillis(1))).as("앞선 시도의 스냅숏 재사용").isEmpty();
        assertThat(processor.findUnexplainedDays(report, null)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "[]                           | 0", "[\"2026-11-30\"]               | 0", "[\"2026-11-22\"]               | 0",
        "[\"2026-11-25\",\"2026-11-25\"]  | 0", "[\"2026-11-25\",\"2026-02-30\"]  | 0", "[\"20261125\"]                 | 0",
        "[20261125]                   | 0", "{}                           | 1", "[]                           | -1",
        "[]                           | \"1\"", "[]                           | 1.0"
    })
    @DisplayName("기록이 없는 날이 없거나 날짜 · 개수 형식이 틀리면 작업 이력을 읽을 대상이 없다")
    void ignoresEmptyOrMalformedMissingDays(String dates, String previousCount) {
        assertThat(processor.findUnexplainedDays(report(dates, previousCount, REPORT_STARTED_AT), REPORT_STARTED_AT)).isEmpty();
    }

    @Test
    @DisplayName("기록이 없는 날이 모두 집계로 덮일 때만 매출 0으로 확인한다")
    void confirmsOnlyWhenEveryMissingDayWasAggregated() {
        LocalDate friday = LocalDate.of(2026, 11, 27);
        var missing = missing(0, WEDNESDAY, friday);
        var wednesday = completion(AFTER_WEEK, result(WEDNESDAY, WEDNESDAY, 1));

        assertThat(processor.confirm(WEEK, missing, List.of())).isEqualTo(SalesReportZeroSales.NONE);
        assertThat(processor.confirm(WEEK, missing, List.of(wednesday))).isEqualTo(SalesReportZeroSales.NONE);
        assertThat(processor.confirm(WEEK, missing, List.of(wednesday, completion(AFTER_WEEK, result(friday, friday, 1)))))
            .isEqualTo(new SalesReportZeroSales(List.of(WEDNESDAY, friday), false));
    }

    @ParameterizedTest
    @CsvSource({"2026-11-25T15:00:00Z, true", "2026-11-25T14:59:59.999999Z, false", "2026-11-25T03:00:00Z, false", "2026-11-26T00:00:00Z, true"})
    @DisplayName("집계 시도가 매장 시간대의 다음 날 0시 이후에 시작했을 때만 그날의 근거다")
    void rejectsAggregationStartedBeforeTheDayEnded(Instant startedAt, boolean confirmed) {
        var evidence = processor.confirm(WEEK, missing(0, WEDNESDAY), List.of(completion(startedAt, result(WEDNESDAY, WEDNESDAY, 1))));

        assertThat(evidence.dates()).isEqualTo(confirmed ? List.of(WEDNESDAY) : List.of());
    }

    @Test
    @DisplayName("여러 날을 집계한 작업은 시작할 때 이미 끝난 날만 덮는다")
    void countsOnlyDaysAlreadyFinishedWhenTheRangeStarted() {
        LocalDate thursday = WEDNESDAY.plusDays(1);
        var overnight = completion(Instant.parse("2026-11-25T15:00:00Z"), result(WEEK.startDate(), thursday, 4));

        assertThat(processor.confirm(WEEK, missing(0, WEDNESDAY), List.of(overnight)).dates()).containsExactly(WEDNESDAY);
        assertThat(processor.confirm(WEEK, missing(0, thursday), List.of(overnight)).dates()).isEmpty();
        assertThat(processor.confirm(WEEK, missing(0, WEDNESDAY), List.of(completion(null, result(WEDNESDAY, WEDNESDAY, 1)))).dates()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"fromDate\":\"2026-11-25\",\"toDate\":\"2026-11-25\",\"processedDays\":2}", "{\"fromDate\":\"2026-11-26\",\"toDate\":\"2026-11-25\",\"processedDays\":0}",
        "{\"fromDate\":\"2026-11-25\",\"toDate\":\"2026-11-25\"}", "{\"fromDate\":20261125,\"toDate\":\"2026-11-25\",\"processedDays\":1}",
        "{\"fromDate\":\"2026-11-25\",\"toDate\":\"2026-11-25\",\"processedDays\":\"1\"}", "[]", "not-json", ""
    })
    @DisplayName("범위와 처리 일수가 맞지 않거나 읽을 수 없는 결과는 근거가 아니다")
    void rejectsInconsistentAggregateResults(String resultJson) {
        assertThat(processor.confirm(WEEK, missing(0, WEDNESDAY), List.of(completion(AFTER_WEEK, resultJson)))).isEqualTo(SalesReportZeroSales.NONE);
    }

    @Test
    @DisplayName("집계 결과는 62일까지만 근거로 쓴다")
    void acceptsAtMostSixtyTwoDays() {
        LocalDate end = WEEK.endDate();

        assertThat(processor.confirm(WEEK, missing(0, WEDNESDAY), List.of(completion(AFTER_WEEK, result(end.minusDays(61), end, 62)))).dates())
            .containsExactly(WEDNESDAY);
        assertThat(processor.confirm(WEEK, missing(0, WEDNESDAY), List.of(completion(AFTER_WEEK, result(end.minusDays(62), end, 63)))).dates()).isEmpty();
    }

    @Test
    @DisplayName("직전 기간은 개수만 있으므로 모든 날짜가 집계됐을 때만 확인한다")
    void confirmsThePreviousPeriodOnlyWhenEveryDayWasAggregated() {
        SalesReportPeriod previous = WEEK.previous();
        var allDays = completion(AFTER_WEEK, result(previous.startDate(), previous.endDate(), 7));
        var sixDays = completion(AFTER_WEEK, result(previous.startDate().plusDays(1), previous.endDate(), 6));

        assertThat(processor.confirm(WEEK, missing(1), List.of(allDays))).isEqualTo(new SalesReportZeroSales(List.of(), true));
        assertThat(processor.confirm(WEEK, missing(1), List.of(sixDays))).isEqualTo(SalesReportZeroSales.NONE);
        assertThat(processor.confirm(WEEK, missing(0, WEDNESDAY), List.of(allDays, completion(AFTER_WEEK, result(WEDNESDAY, WEDNESDAY, 1)))))
            .as("직전 기간에 기록이 없는 날이 없으면 확인 표시를 남기지 않는다").isEqualTo(new SalesReportZeroSales(List.of(WEDNESDAY), false));
    }

    private static SalesReportMissingDays missing(long previousCount, LocalDate... dates) {
        return new SalesReportMissingDays(Arrays.asList(dates), previousCount);
    }

    private static JobSystemCompletion completion(Instant startedAt, String resultJson) {
        return new JobSystemCompletion(1, startedAt, REPORT_STARTED_AT.minusSeconds(60), resultJson);
    }

    private static String result(LocalDate from, LocalDate to, int processedDays) {
        return "{\"processedDays\":%d,\"truncatedDays\":0,\"fromDate\":\"%s\",\"toDate\":\"%s\"}".formatted(processedDays, from, to);
    }

    private static SalesReport report(String missingDates, String previousCount, Instant generatedAt) {
        return new SalesReport(101, WEEK, SalesReport.Source.SCHEDULED, 102L, "v2",
            "{\"missingDates\":%s,\"previousMissingDateCount\":%s}".formatted(missingDates, previousCount), generatedAt);
    }
}
