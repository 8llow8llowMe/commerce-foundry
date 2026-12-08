package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.AVAILABLE;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.CURRENCY_MISSING;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.DAILY_DATA_MISSING;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.LEGACY_DEFINITION;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.MALFORMED_SNAPSHOT;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.PARTIAL;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_MISMATCH;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.UNSUPPORTED_DEFINITION;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.DAILY;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.WEEKLY;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Day;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

class AssistantSalesSnapshotProcessorTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    private static final LocalDate START = LocalDate.of(2026, 11, 23);
    private static final SalesReportPeriod WEEK = SalesReportPeriod.containing(WEEKLY, START);
    private static final long JOB_ID = 700L;
    private static final String ZERO_POINT = point("2026-11-23", "0");

    private final AssistantSalesSnapshotProcessor processor = new AssistantSalesSnapshotProcessor(JsonMapper.builder().build());

    @Test
    void distinguishesMissingCurrencyMissingDailyEvidenceAndPartialEvidence() {
        assertThat(read(snapshot(currency("USD", "999", ZERO_POINT))).status()).isEqualTo(CURRENCY_MISSING);
        assertThat(read(snapshot(currency("KRW", "0", ""))).status()).isEqualTo(DAILY_DATA_MISSING);

        var partial = read(snapshot(currency("KRW", "10", point("2026-11-29", "10") + "," + ZERO_POINT)));
        assertThat(partial.status()).isEqualTo(PARTIAL);
        assertThat(partial.dailyNetSales()).containsExactly(new Day(START, 0L), new Day(START.plusDays(6), 10L));
        assertThat(partial.periodNetSales()).isNull();
    }

    @Test
    void requiresBothFullCoverageAndAnExactNonWrappingTotal() {
        var complete = read(snapshot(currency("KRW", "5", weekPoints("5", "0"))));
        assertThat(complete.status()).isEqualTo(AVAILABLE);
        assertThat(complete.dailyNetSales()).hasSize(7);
        assertThat(complete.periodNetSales()).isEqualTo(5L);

        var disagreement = read(snapshot(currency("KRW", "4", weekPoints("5", "0"))));
        assertThat(disagreement.status()).isEqualTo(MALFORMED_SNAPSHOT);
        assertThat(disagreement.dailyNetSales()).isEmpty();
        assertThat(disagreement.periodNetSales()).isNull();

        var wrapped = read(snapshot(currency("KRW", "1", weekPoints(Long.toString(Long.MAX_VALUE), Long.toString(Long.MAX_VALUE), "3"))));
        assertThat(wrapped.status()).isEqualTo(MALFORMED_SNAPSHOT);
        assertThat(wrapped.periodNetSales()).isNull();
    }

    @Test
    void requiresMatchingRowAndSnapshotMetadataAndRecognizesSnapshotVersions() {
        String json = snapshot(currency("KRW", "0", ZERO_POINT));
        assertThat(read(json.replace("Asia/Seoul", "UTC")).status()).isEqualTo(SOURCE_MISMATCH);
        assertThat(read(json.replace("2026-11-29", "2026-11-30")).status()).isEqualTo(SOURCE_MISMATCH);
        assertThat(read(json.replace("WEEKLY", "MONTHLY")).status()).isEqualTo(SOURCE_MISMATCH);
        assertThat(processor.read(report(WEEK, JOB_ID, "v1", json), JOB_ID, WEEK, ZONE, KRW).status()).isEqualTo(LEGACY_DEFINITION);
        assertThat(processor.read(report(WEEK, JOB_ID, "v3", json), JOB_ID, WEEK, ZONE, KRW).status()).isEqualTo(UNSUPPORTED_DEFINITION);
        assertThat(processor.read(report(WEEK, JOB_ID + 1, "v2", json), JOB_ID, WEEK, ZONE, KRW).status()).isEqualTo(SOURCE_MISMATCH);
        assertThat(processor.read(report(SalesReportPeriod.containing(DAILY, START), JOB_ID, "v2", json), JOB_ID, WEEK, ZONE, KRW).status())
            .isEqualTo(SOURCE_MISMATCH);
    }

    @ParameterizedTest
    @MethodSource("malformedSnapshots")
    void rejectsMalformedSnapshotsWithoutReturningPartialFacts(String json) {
        var evidence = read(json);
        assertThat(evidence.status()).isEqualTo(MALFORMED_SNAPSHOT);
        assertThat(evidence.dailyNetSales()).isEmpty();
        assertThat(evidence.periodNetSales()).isNull();
    }

    private static Stream<String> malformedSnapshots() {
        String validSection = currency("KRW", "0", ZERO_POINT);
        return Stream.of(
            "{",
            snapshot(validSection) + " {}",
            snapshot(validSection).replace("\"zone\":", "\"zone\":\"Asia/Seoul\",\"zone\":"),
            snapshot(validSection).replace("\"zone\":\"Asia/Seoul\"", "\"zone\":null"),
            snapshot(validSection.replace("\"dailyNetSales\":[" + ZERO_POINT + "]", "\"dailyNetSales\":null")),
            snapshot(currency("KRW", "0", ZERO_POINT + "," + ZERO_POINT)),
            snapshot(validSection + "," + validSection),
            snapshot(currency("KRW", "0", point("2026-11-22", "0"))),
            snapshot(currency("KRW", "0", point("2026-11-30", "0"))),
            snapshot(currency("KRW", "0", point("2026-11-31", "0"))),
            snapshot(currency("KRW", "0", point("2026-11-23", "\"0\""))),
            snapshot(currency("KRW", "0", point("2026-11-23", "1.0"))),
            snapshot(currency("KRW", "0", point("2026-11-23", "9223372036854775808"))),
            snapshot(currency("KRW", "-1", ZERO_POINT)),
            snapshot(currency("KRW", "0", point("2026-11-23", "-1"))),
            snapshot(currency("KRW", "0", weekPoints("-1", "1"))),
            snapshot(currency("KRW", "1", ZERO_POINT)),
            snapshot(currency("KRW", "1", "")),
            snapshot(currency("KRW", "null", ZERO_POINT))
        );
    }

    private AssistantSalesQuestionEvidence read(String json) {
        return processor.read(report(WEEK, JOB_ID, "v2", json), JOB_ID, WEEK, ZONE, KRW);
    }

    private static SalesReport report(SalesReportPeriod period, long jobId, String version, String json) {
        return new SalesReport(800L, period, SalesReport.Source.REQUESTED, jobId, version, json, Instant.parse("2026-11-30T01:00:00Z"));
    }

    private static String snapshot(String sections) {
        return """
            {"periodType":"WEEKLY","startDate":"2026-11-23","endDate":"2026-11-29","zone":"Asia/Seoul","currencies":[%s]}
            """.formatted(sections);
    }

    private static String currency(String currency, String total, String points) {
        return """
            {"currency":"%s","totals":{"netAmount":%s},"dailyNetSales":[%s]}
            """.formatted(currency, total, points);
    }

    private static String point(String day, String amount) {
        return "{\"date\":\"%s\",\"netAmount\":%s}".formatted(day, amount);
    }

    private static String weekPoints(String... amounts) {
        var dates = WEEK.dates();
        return IntStream.range(0, dates.size())
            .mapToObj(index -> point(dates.get(index).toString(), index < amounts.length ? amounts[index] : "0"))
            .collect(Collectors.joining(","));
    }
}
