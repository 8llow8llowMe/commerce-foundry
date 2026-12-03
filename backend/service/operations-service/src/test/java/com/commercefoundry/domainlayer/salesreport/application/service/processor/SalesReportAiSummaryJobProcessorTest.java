package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryFact;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportAiSummaryPort;
import com.commercefoundry.domainlayer.salesreport.application.service.SalesReportAiSummaryInputFacade;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

class SalesReportAiSummaryJobProcessorTest {

    private static final long REPORT_ID = 101;
    private static final long PARENT_JOB_ID = 102;
    private static final long SUMMARY_JOB_ID = 103;
    private static final String STORED = """
        {
          "previousMissingDateCount": 0,
          "missingDates": [],
          "currencies": [
            {
              "currency": "KRW",
              "totals": {"orderCount": 9, "grossAmount": 9223372036854775807, "refundedAmount": 0, "netAmount": 9223372036854775807},
              "comparison": {"previousOrderCount": 1, "previousGrossAmount": 100, "previousNetAmount": 100,
                "netAmount": {"difference": 9223372036854775707}},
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
            List<SalesReportSummaryFact> facts = invocation.getArgument(0);
            assertThat(facts).extracting(SalesReportSummaryFact::id).noneMatch(id -> id.endsWith("_CHANGE"));
            assertThat(facts).extracting(SalesReportSummaryFact::text)
                .contains("저장 집계 기준 KRW 결제 금액은 9,223,372,036,854,775,807원입니다.")
                .allSatisfy(line -> assertThat(line).doesNotContain("TEST-NAME", "TEST-CATEGORY"));
            return SELECTED;
        });

        SalesReportAiSummaryJobProcessor handler = handler();
        String raw = handler.execute(execution).resultJson();
        assertThat(summaries.readResult(PARENT_JOB_ID, REPORT_ID, raw)).isEqualTo(LINES);
        assertThat(summaries.readResult(PARENT_JOB_ID + 1, REPORT_ID, raw)).isEmpty();
        assertThat(summaries.readResult(PARENT_JOB_ID, REPORT_ID + 1, raw)).isEmpty();
        assertThat(handler.options().maxAttempts()).isEqualTo(1);
        assertThat(handler.options().maxConcurrencyPerInstance()).isEqualTo(1);
        assertThat(handler.options().maxRunDuration()).isEqualTo(Duration.ofMinutes(15));
        assertThat(handler.permission()).isEqualTo(AdminPermission.REPORT_READ);
    }

    @Test
    void refusesUnknownVersionsMissingDatesEmptyCurrenciesAndMalformedTotals() {
        assertThat(summaries.facts(report("v3", STORED))).isEmpty();
        assertThat(summaries.facts(report("v1", STORED.replace("\"missingDates\": []", "\"missingDates\": [\"2026-11-28\"]")))).isEmpty();
        assertThat(summaries.facts(report("v1", "{\"previousMissingDateCount\":0,\"missingDates\":[],\"currencies\":[]}"))).isEmpty();
        assertThat(summaries.facts(report("v1", STORED.replace("9223372036854775807", "9223372036854775808")))).isEmpty();
        assertThat(summaries.facts(report("v1", STORED.replace("\"KRW\"", "\"USD\"")))).isEmpty();
        assertThat(summaries.facts(report("v1", STORED + "{}"))).isEmpty();
    }

    @Test
    void skipsSummaryWhenAnyStoredCurrencyHasInconsistentNetAmount() {
        String inconsistent = STORED.replace("\"netAmount\": -15", "\"netAmount\": -14");
        assertThat(summaries.facts(report("v2", inconsistent))).isEmpty();
    }

    @Test
    void skipsComparisonWhenPreviousDatesAreMissingOrDifferenceDoesNotFitLong() {
        var root = mapper.readTree(STORED);
        ((ArrayNode) root.path("currencies")).remove(1);
        String singleCurrency = mapper.writeValueAsString(root);
        assertThat(summaries.facts(report("v2", singleCurrency))).extracting(SalesReportSummaryFact::text)
            .contains("저장 집계 기준 KRW 직전 기간 대비 순매출 증감액은 9,223,372,036,854,775,707원입니다.");

        String previousMissing = singleCurrency.replace("\"previousMissingDateCount\":0", "\"previousMissingDateCount\":1");
        assertThat(summaries.facts(report("v1", previousMissing))).extracting(SalesReportSummaryFact::id)
            .contains("KRW_NET_AMOUNT").noneMatch(id -> id.endsWith("_CHANGE"));
        String overflow = singleCurrency.replace("\"previousNetAmount\":100", "\"previousNetAmount\":-100");
        assertThat(summaries.facts(report("v1", overflow))).extracting(SalesReportSummaryFact::id).doesNotContain("KRW_NET_AMOUNT_CHANGE");
    }

    @Test
    void omitsUnknownDuplicateOrEmptySelections() {
        prepare("v1", STORED, 65536);
        when(ai.select(anyList(), eq(SUMMARY_JOB_ID))).thenReturn(
            List.of("KRW_ORDER_COUNT", "USD_NET_AMOUNT", "UNKNOWN"),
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
        when(input.findReport(PARENT_JOB_ID)).thenReturn(Optional.empty());

        assertThat(handler().execute(execution).resultJson()).isNull();
        verifyNoInteractions(ai);
    }

    private void prepare(String version, String resultJson, int maxResultBytes) {
        when(execution.payloadJson()).thenReturn(summaries.jobRequest(PARENT_JOB_ID).payloadJson());
        when(execution.jobId()).thenReturn(SUMMARY_JOB_ID);
        when(input.findReport(PARENT_JOB_ID)).thenReturn(Optional.of(report(version, resultJson)));
        when(jobs.result()).thenReturn(new JobProperties.Result(maxResultBytes));
    }

    private SalesReportAiSummaryJobProcessor handler() {
        return new SalesReportAiSummaryJobProcessor(summaries, input, ai, jobs);
    }

    private static SalesReport report(String version, String resultJson) {
        return new SalesReport(REPORT_ID, SalesReportPeriod.containing(SalesReportPeriod.Type.DAILY, LocalDate.of(2026, 11, 28)),
            SalesReport.Source.SCHEDULED, PARENT_JOB_ID, version, resultJson, Instant.parse("2026-11-29T00:00:00Z"));
    }
}
