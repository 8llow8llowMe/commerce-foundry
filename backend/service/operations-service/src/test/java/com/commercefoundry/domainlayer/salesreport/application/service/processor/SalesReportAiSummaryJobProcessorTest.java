package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.salesreport.application.info.SalesReportInfo;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportContent;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportStoredSummary;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryCandidate;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryFact;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryInput;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportZeroSales;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportAiSummaryPort;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesDailyRowsQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.service.SalesReportAiSummaryInputFacade;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class SalesReportAiSummaryJobProcessorTest {

    private static final long REPORT_ID = 101;
    private static final long PARENT_JOB_ID = 102;
    private static final long SUMMARY_JOB_ID = 103;
    private static final SalesReportPeriod DAY = SalesReportPeriod.containing(SalesReportPeriod.Type.DAILY, LocalDate.of(2026, 11, 28));
    private static final SalesReportPeriod WEEK = SalesReportPeriod.containing(SalesReportPeriod.Type.WEEKLY, DAY.startDate());
    private static final String STORED = """
        {
          "periodType": "DAILY", "startDate": "2026-11-28", "endDate": "2026-11-28",
          "previousStartDate": "2026-11-27", "previousEndDate": "2026-11-27",
          "previousMissingDateCount": 0,
          "missingDates": [],
          "currencies": [
            {
              "currency": "KRW",
              "totals": {"orderCount": 9, "grossAmount": 9223372036854775807, "refundedAmount": 0, "netAmount": 9223372036854775807},
              "comparison": {"previousOrderCount": 1, "previousGrossAmount": 100, "previousNetAmount": 100,
                "netAmount": {"difference": 9223372036854775707}},
              "dailyNetSales": [{"date": "2026-11-28", "netAmount": 9223372036854775807}],
              "topProducts": [{"productName": "TEST-NAME"}],
              "categories": [{"rootCategoryName": "TEST-CATEGORY"}]
            },
            {
              "currency": "USD",
              "totals": {"orderCount": 0, "grossAmount": 0, "refundedAmount": 15, "netAmount": -15},
              "comparison": {"previousOrderCount": 0, "previousGrossAmount": 0, "previousNetAmount": 0,
                "netAmount": {"difference": -15}}
            }
          ]
        }
        """;

    private static final List<String> SELECTED = List.of("USD_NET_AMOUNT", "KRW_ORDER_COUNT", "KRW_GROSS_AMOUNT");
    private static final List<String> LINES = List.of("저장 집계 기준 USD 순매출은 -0.15달러입니다.", "저장 집계 기준 KRW 결제 주문 수는 9건입니다.",
        "저장 집계 기준 KRW 결제 금액은 9,223,372,036,854,775,807원입니다.");

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final SalesReportSummaryProcessor summaries = new SalesReportSummaryProcessor(mapper, true);
    private final SalesReportAiSummaryInputFacade input = mock(SalesReportAiSummaryInputFacade.class);
    private final SalesReportAiSummaryPort ai = mock(SalesReportAiSummaryPort.class);
    private final JobExecution execution = mock(JobExecution.class);
    private final JobProperties jobs = mock(JobProperties.class);

    @Test
    void configurationDefaultsOffWithoutReadingOrCallingAi() {
        new ApplicationContextRunner().withBean(ObjectMapper.class, () -> mapper)
            .withUserConfiguration(SalesReportSummaryProcessor.class)
            .run(context -> {
                SalesReportSummaryProcessor disabled = context.getBean(SalesReportSummaryProcessor.class);
                assertThat(disabled.enabled()).isFalse();
                assertThat(new SalesReportAiSummaryJobProcessor(disabled, input, ai, jobs).execute(execution).resultJson()).isNull();
                verifyNoInteractions(input, ai, execution, jobs);
            });
    }

    @ParameterizedTest
    @ValueSource(strings = {"v1", "v2"})
    void selectsExactStoredPhrasesFromKnownSavedVersions(String reportVersion) {
        prepare(reportVersion, STORED, 65536);
        when(ai.select(anyList(), eq(SUMMARY_JOB_ID))).thenAnswer(invocation -> {
            List<SalesReportSummaryCandidate> facts = invocation.getArgument(0);
            assertThat(facts).extracting(SalesReportSummaryCandidate::id).noneMatch(id -> id.endsWith("_CHANGE"));
            assertThat(facts).extracting(SalesReportSummaryCandidate::evidence)
                .contains("저장 집계 기준 KRW 결제 금액은 9,223,372,036,854,775,807원입니다.")
                .allSatisfy(line -> assertThat(line).doesNotContain("TEST-NAME", "TEST-CATEGORY"));
            return SELECTED;
        });

        SalesReportAiSummaryJobProcessor handler = handler();
        String raw = handler.execute(execution).resultJson();
        assertThat(lines(PARENT_JOB_ID, REPORT_ID, raw)).isEqualTo(LINES);
        assertThat(lines(PARENT_JOB_ID + 1, REPORT_ID, raw)).isEmpty();
        assertThat(lines(PARENT_JOB_ID, REPORT_ID + 1, raw)).isEmpty();
        assertThat(handler.options().maxAttempts()).isEqualTo(1);
        assertThat(handler.options().maxConcurrencyPerInstance()).isEqualTo(1);
        assertThat(handler.options().maxRunDuration()).isEqualTo(Duration.ofMinutes(15));
        assertThat(handler.permission()).isEqualTo(AdminPermission.REPORT_READ);
    }

    @Test
    void refusesUnknownVersionsMissingDatesEmptyCurrenciesAndMalformedTotals() {
        assertThat(facts(report("v3", STORED))).isEmpty();
        assertThat(facts(report("v1", STORED.replace("\"missingDates\": []", "\"missingDates\": [\"2026-11-28\"]")))).isEmpty();
        assertThat(facts(report("v1", "{\"previousMissingDateCount\":0,\"missingDates\":[],\"currencies\":[]}"))).isEmpty();
        assertThat(facts(report("v1", STORED.replace("9223372036854775807", "9223372036854775808")))).isEmpty();
        assertThat(facts(report("v1", STORED.replace("\"KRW\"", "\"USD\"")))).isEmpty();
        assertThat(facts(report("v1", STORED + "{}"))).isEmpty();
    }

    @Test
    void skipsSummaryWhenAnyStoredCurrencyHasInconsistentNetAmount() {
        String inconsistent = STORED.replace("\"netAmount\": -15", "\"netAmount\": -14");
        assertThat(facts(report("v2", inconsistent))).isEmpty();
    }

    @Test
    void skipsComparisonWhenPreviousDatesAreMissingOrDifferenceDoesNotFitLong() {
        var root = mapper.readTree(STORED);
        ((ArrayNode) root.path("currencies")).remove(1);
        String singleCurrency = mapper.writeValueAsString(root);
        assertThat(facts(report("v2", singleCurrency))).extracting(SalesReportSummaryFact::text)
            .contains("저장 집계 기준 KRW 직전 기간 대비 순매출 증감액은 9,223,372,036,854,775,707원입니다.");

        String previousMissing = singleCurrency.replace("\"previousMissingDateCount\":0", "\"previousMissingDateCount\":1");
        assertThat(facts(report("v1", previousMissing))).extracting(SalesReportSummaryFact::id)
            .contains("KRW_NET_AMOUNT").noneMatch(id -> id.endsWith("_CHANGE"));
        String overflow = singleCurrency.replace("\"previousNetAmount\":100", "\"previousNetAmount\":-100");
        assertThat(facts(report("v1", overflow))).extracting(SalesReportSummaryFact::id).doesNotContain("KRW_NET_AMOUNT_CHANGE");
    }

    @ParameterizedTest
    @CsvSource({"v1, false", "v2, false", "v2, true"})
    void onlyStoresComparisonWhenPaymentOnlyDatesAreBackedByOrderSummaries(String version, boolean hasOrderSummary) {
        LocalDate lastDay = WEEK.endDate();
        var current = WEEK.dates().stream().filter(date -> hasOrderSummary || !date.equals(lastDay))
            .map(date -> orderSummary(date, date.equals(lastDay) ? 0 : 2000)).toList();
        var rows = new SalesDailyRowsQueryResult(current, List.of(),
            List.of(new SalesDailyRowsQueryResult.PaymentMethod(lastDay, "KRW", "CARD", 1, 90000)), List.of());
        var previous = WEEK.previous().dates().stream().map(date -> orderSummary(date, 1000)).toList();
        var content = SalesReportContent.assemble(WEEK, ZoneId.of("Asia/Seoul"), rows, previous, version.equals("v2"));
        assertThat(content.missingDates()).isEmpty();
        assertThat(content.currencies().getFirst().comparison().netAmount().difference()).isEqualTo(5000);
        SalesReport snapshot = report(version, WEEK, mapper.writeValueAsString(content));
        prepare(snapshot, 65536);
        when(ai.select(anyList(), eq(SUMMARY_JOB_ID))).thenAnswer(invocation -> {
            List<SalesReportSummaryCandidate> facts = invocation.getArgument(0);
            assertThat(facts).extracting(SalesReportSummaryCandidate::evidence).noneMatch(line -> line.contains("90,000"));
            assertThat(facts.stream().anyMatch(fact -> fact.id().equals("KRW_NET_AMOUNT_CHANGE"))).isEqualTo(hasOrderSummary);
            return List.of("KRW_GROSS_AMOUNT", "KRW_NET_AMOUNT", "KRW_NET_AMOUNT_CHANGE");
        });

        var comparisonLines = List.of("저장 집계 기준 KRW 결제 금액은 12,000원입니다.", "저장 집계 기준 KRW 순매출은 12,000원입니다.",
            "저장 집계 기준 KRW 직전 기간 대비 순매출 증감액은 5,000원입니다.");
        String result = handler().execute(execution).resultJson();
        if (hasOrderSummary) {
            assertThat(lines(PARENT_JOB_ID, REPORT_ID, result)).containsExactlyElementsOf(comparisonLines);
        } else {
            assertThat(result).isNull();
        }
        var detail = new SalesReportInfo(REPORT_ID, WEEK.type(), WEEK.startDate(), WEEK.endDate(), snapshot.source(), PARENT_JOB_ID,
            version, snapshot.generatedAt(), mapper.readTree(snapshot.resultJson()), content.notices());
        assertThat(summaries.matchesSnapshot(withoutZeroSales(comparisonLines), detail)).isEqualTo(hasOrderSummary);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing prior period", "wrong prior dates", "invalid date type", "missing daily amount", "inconsistent daily amount"})
    void keepsCurrentTotalsAndRejectsUnsupportedComparison(String missingEvidence) {
        var rows = new SalesDailyRowsQueryResult(List.of(orderSummary(DAY.startDate(), 2000)), List.of(), List.of(), List.of());
        var previous = missingEvidence.equals("missing prior period") ? List.<SalesDailyRowsQueryResult.Summary>of()
            : List.of(orderSummary(DAY.previous().startDate(), 1000));
        var content = SalesReportContent.assemble(DAY, ZoneId.of("Asia/Seoul"), rows, previous, true);
        ObjectNode snapshot = mapper.valueToTree(content);
        var dailyPoint = (ObjectNode) snapshot.path("currencies").path(0).path("dailyNetSales").path(0);
        switch (missingEvidence) {
            case "wrong prior dates" -> snapshot.put("previousStartDate", DAY.startDate().toString());
            case "invalid date type" -> dailyPoint.put("date", 20261128);
            case "missing daily amount" -> dailyPoint.remove("netAmount");
            case "inconsistent daily amount" -> dailyPoint.put("netAmount", 90000);
        }
        prepare("v2", mapper.writeValueAsString(snapshot), 65536);
        when(ai.select(anyList(), eq(SUMMARY_JOB_ID))).thenReturn(
            List.of("KRW_GROSS_AMOUNT", "KRW_NET_AMOUNT", "KRW_NET_AMOUNT_CHANGE"),
            List.of("KRW_GROSS_AMOUNT", "KRW_NET_AMOUNT", "KRW_REFUNDED_AMOUNT"));

        assertThat(handler().execute(execution).resultJson()).isNull();
        String result = handler().execute(execution).resultJson();
        assertThat(lines(PARENT_JOB_ID, REPORT_ID, result)).containsExactly(
            "저장 집계 기준 KRW 결제 금액은 2,000원입니다.", "저장 집계 기준 KRW 순매출은 2,000원입니다.", "저장 집계 기준 KRW 환불 금액은 0원입니다.");
    }

    @ParameterizedTest
    @CsvSource({"2000, 1000, +100.00%", "1000, 4000, -75.00%", "1000, 3000, -66.67%", "1000, 1000, 0.00%"})
    void rendersNetChangeRateOnlyFromVerifiedStoredRate(long currentNet, long previousNet, String percent) {
        var rows = new SalesDailyRowsQueryResult(List.of(orderSummary(DAY.startDate(), currentNet)), List.of(), List.of(), List.of());
        var content = SalesReportContent.assemble(DAY, ZoneId.of("Asia/Seoul"), rows, List.of(orderSummary(DAY.previous().startDate(), previousNet)), true);
        String json = mapper.writeValueAsString(content);
        String rateLine = "저장 집계 기준 KRW 직전 기간 대비 순매출 증감률은 " + percent + "입니다.";
        prepare("v2", json, 65536);
        when(ai.select(anyList(), eq(SUMMARY_JOB_ID))).thenReturn(List.of("KRW_NET_AMOUNT", "KRW_NET_AMOUNT_CHANGE", "KRW_NET_AMOUNT_CHANGE_RATE"));

        String result = handler().execute(execution).resultJson();
        List<String> lines = lines(PARENT_JOB_ID, REPORT_ID, result);
        assertThat(lines).hasSize(3).last().isEqualTo(rateLine);
        var detail = new SalesReportInfo(REPORT_ID, DAY.type(), DAY.startDate(), DAY.endDate(), SalesReport.Source.SCHEDULED, PARENT_JOB_ID,
            "v2", Instant.parse("2026-11-30T00:00:00Z"), mapper.readTree(json), content.notices());
        assertThat(summaries.matchesSnapshot(withoutZeroSales(lines), detail)).isTrue();

        // 저장 증감률이 증감액 ÷ 직전 순매출과 다르거나 숫자가 아니면 증감률 문장만 후보에서 빠진다.
        ObjectNode tampered = mapper.valueToTree(content);
        var netChange = (ObjectNode) tampered.path("currencies").path(0).path("comparison").path("netAmount");
        for (String stored : List.of("wrong number", "string", "null")) {
            switch (stored) {
                case "wrong number" -> netChange.put("rate", new BigDecimal("0.1234"));
                case "string" -> netChange.put("rate", netChange.path("rate").asString());
                default -> netChange.putNull("rate");
            }
            assertThat(facts(report("v2", mapper.writeValueAsString(tampered)))).extracting(SalesReportSummaryFact::id)
                .contains("KRW_NET_AMOUNT_CHANGE").doesNotContain("KRW_NET_AMOUNT_CHANGE_RATE");
            var tamperedDetail = new SalesReportInfo(REPORT_ID, DAY.type(), DAY.startDate(), DAY.endDate(), SalesReport.Source.SCHEDULED,
                PARENT_JOB_ID, "v2", Instant.parse("2026-11-30T00:00:00Z"), tampered.deepCopy(), content.notices());
            assertThat(summaries.matchesSnapshot(withoutZeroSales(lines), tamperedDetail)).isFalse();
        }
    }

    @Test
    void omitsInventedAmountDuplicateOrEmptySelections() {
        prepare("v1", STORED, 65536);
        when(ai.select(anyList(), eq(SUMMARY_JOB_ID))).thenReturn(
            List.of("KRW_ORDER_COUNT", "USD_NET_AMOUNT", "저장 집계 기준 USD 순매출은 90,000.00달러입니다."),
            List.of("KRW_ORDER_COUNT", "KRW_ORDER_COUNT", "USD_NET_AMOUNT"),
            List.of());

        assertThat(handler().execute(execution).resultJson()).isNull();
        assertThat(handler().execute(execution).resultJson()).isNull();
        assertThat(handler().execute(execution).resultJson()).isNull();
    }

    @Test
    void omitsResultWhenConfiguredJobResultLimitIsExceeded() {
        prepare("v2", STORED, 16);
        when(ai.select(anyList(), eq(SUMMARY_JOB_ID))).thenReturn(SELECTED);

        assertThat(handler().execute(execution).resultJson()).isNull();
    }

    @Test
    void skipsAiWhenTheParentResultCannotBeVerified() {
        when(execution.payloadJson()).thenReturn(summaries.jobRequest(PARENT_JOB_ID).payloadJson());
        when(input.findInput(PARENT_JOB_ID)).thenReturn(Optional.empty());

        assertThat(handler().execute(execution).resultJson()).isNull();
        verifyNoInteractions(ai);
    }

    private void prepare(String version, String resultJson, int maxResultBytes) {
        prepare(report(version, resultJson), maxResultBytes);
    }

    private void prepare(SalesReport report, int maxResultBytes) {
        when(execution.payloadJson()).thenReturn(summaries.jobRequest(PARENT_JOB_ID).payloadJson());
        when(execution.jobId()).thenReturn(SUMMARY_JOB_ID);
        when(input.findInput(PARENT_JOB_ID)).thenReturn(Optional.of(new SalesReportSummaryInput(report, SalesReportZeroSales.NONE)));
        when(jobs.result()).thenReturn(new JobProperties.Result(maxResultBytes));
    }

    private List<SalesReportSummaryFact> facts(SalesReport report) {
        return summaries.facts(report, SalesReportZeroSales.NONE);
    }

    private List<String> lines(long parentJobId, long reportId, String resultJson) {
        return summaries.readResult(parentJobId, reportId, resultJson).map(SalesReportStoredSummary::lines).orElseGet(List::of);
    }

    private static SalesReportStoredSummary withoutZeroSales(List<String> lines) {
        return new SalesReportStoredSummary(lines, SalesReportZeroSales.NONE);
    }

    private SalesReportAiSummaryJobProcessor handler() {
        return new SalesReportAiSummaryJobProcessor(summaries, input, ai, jobs);
    }

    private static SalesReport report(String version, String resultJson) {
        return report(version, DAY, resultJson);
    }

    private static SalesReport report(String version, SalesReportPeriod period, String resultJson) {
        return new SalesReport(REPORT_ID, period, SalesReport.Source.SCHEDULED, PARENT_JOB_ID, version, resultJson, Instant.parse("2026-11-30T00:00:00Z"));
    }

    private static SalesDailyRowsQueryResult.Summary orderSummary(LocalDate date, long netAmount) {
        return new SalesDailyRowsQueryResult.Summary(date, "KRW", "DOMESTIC", netAmount == 0 ? 0 : 1, netAmount, 0, netAmount, 0, 0, "v1");
    }
}
