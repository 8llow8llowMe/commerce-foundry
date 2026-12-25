package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.salesreport.application.info.SalesReportInfo;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportContent;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportStoredSummary;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryFact;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportZeroSales;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesDailyRowsQueryResult;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 매출 0으로 확인한 날이 후보 · 저장 결과 · 조회 대조에 미치는 범위. */
class SalesReportSummaryZeroSalesTest {

    private static final long REPORT_ID = 101;
    private static final long JOB_ID = 102;
    private static final Instant GENERATED_AT = Instant.parse("2026-11-29T22:30:00Z");
    private static final LocalDate WEDNESDAY = LocalDate.of(2026, 11, 25);
    private static final SalesReportPeriod WEEK = SalesReportPeriod.containing(SalesReportPeriod.Type.WEEKLY, WEDNESDAY);
    private static final SalesReportPeriod DAY = SalesReportPeriod.containing(SalesReportPeriod.Type.DAILY, WEDNESDAY);
    private static final SalesReportZeroSales WEDNESDAY_ZERO = new SalesReportZeroSales(List.of(WEDNESDAY), false);
    private static final List<String> TOTALS = List.of("KRW_ORDER_COUNT", "KRW_GROSS_AMOUNT", "KRW_REFUNDED_AMOUNT", "KRW_NET_AMOUNT");
    private static final List<String> SELECTED = List.of("KRW_ORDER_COUNT", "KRW_NET_AMOUNT", "KRW_NET_AMOUNT_CHANGE");

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final SalesReportSummaryProcessor summaries = new SalesReportSummaryProcessor(mapper, true);

    @ParameterizedTest
    @ValueSource(strings = {"v1", "v2"})
    @DisplayName("매출 0인 일간 리포트는 집계가 확인됐을 때만 0과 직전 대비 증감을 후보로 만든다")
    void summarizesAConfirmedZeroSalesDay(String version) {
        ObjectNode snapshot = content(DAY, List.of(), List.of(), summaries(DAY.previous().dates()), version);

        assertThat(facts(version, DAY, snapshot, SalesReportZeroSales.NONE)).isEmpty();
        assertThat(facts(version, DAY, snapshot, WEDNESDAY_ZERO)).extracting(SalesReportSummaryFact::text).containsExactly(
            "저장 집계 기준 KRW 결제 주문 수는 0건입니다.", "저장 집계 기준 KRW 결제 금액은 0원입니다.", "저장 집계 기준 KRW 환불 금액은 0원입니다.",
            "저장 집계 기준 KRW 순매출은 0원입니다.", "저장 집계 기준 KRW 직전 기간 대비 순매출 증감액은 -1,000원입니다.",
            "저장 집계 기준 KRW 직전 기간 대비 순매출 증감률은 -100.00%입니다.");
    }

    @Test
    @DisplayName("통화 칸이 없는 매출 0 리포트는 확인돼도 요약하지 않는다")
    void skipsWhenNoCurrencyIsStored() {
        ObjectNode snapshot = content(DAY, List.of(), List.of(), List.of(), "v2");
        assertThat(facts("v2", DAY, snapshot, new SalesReportZeroSales(List.of(WEDNESDAY), true))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"v1", "v2"})
    @DisplayName("주간 리포트의 빈 날이 저장된 목록과 정확히 같게 확인됐을 때만 합계와 증감을 후보로 만든다")
    void requiresTheExactConfirmedDates(String version) {
        ObjectNode snapshot = weekWithoutWednesday(version);

        assertThat(facts(version, WEEK, snapshot, WEDNESDAY_ZERO)).extracting(SalesReportSummaryFact::id).containsAll(TOTALS)
            .contains("KRW_NET_AMOUNT_CHANGE", "KRW_NET_AMOUNT_CHANGE_RATE");
        assertThat(facts(version, WEEK, snapshot, SalesReportZeroSales.NONE)).isEmpty();
        assertThat(facts(version, WEEK, snapshot, new SalesReportZeroSales(List.of(), true))).isEmpty();
        assertThat(facts(version, WEEK, snapshot, new SalesReportZeroSales(List.of(WEDNESDAY, WEDNESDAY.plusDays(1)), false))).isEmpty();
        assertThat(facts(version, WEEK, snapshot, new SalesReportZeroSales(List.of(WEDNESDAY), true))).as("직전 기간에 빈 날이 없다").isEmpty();
        snapshot.putArray("missingDates").add("2026-11-25").add("2026-11-25");
        assertThat(facts(version, WEEK, snapshot, new SalesReportZeroSales(List.of(WEDNESDAY, WEDNESDAY), false))).isEmpty();
    }

    @Test
    @DisplayName("기간 일부만 매출 0이면 합계가 0인 통화는 계속 건너뛴다")
    void keepsSkippingACurrencySeenOnlyInThePreviousPeriod() {
        var previous = List.of(summary(WEEK.previous().startDate(), "USD", 500));
        ObjectNode snapshot = content(WEEK, summaries(daysExcept(WEDNESDAY)), List.of(), previous, "v2");

        assertThat(facts("v2", WEEK, snapshot, WEDNESDAY_ZERO)).extracting(SalesReportSummaryFact::id).containsAll(TOTALS)
            .noneMatch(id -> id.startsWith("USD_"));
    }

    @Test
    @DisplayName("일별 순매출은 확인한 날만 건너뛸 수 있고 결제수단만 있는 날은 증감 후보를 막는다")
    void skipsOnlyConfirmedDaysInTheDailyTrend() {
        LocalDate thursday = WEDNESDAY.plusDays(1);
        var paymentOnly = List.of(new SalesDailyRowsQueryResult.PaymentMethod(thursday, "KRW", "CARD", 1, 90_000));
        ObjectNode paymentOnlyDay = content(WEEK, summaries(daysExcept(WEDNESDAY, thursday)), paymentOnly, summaries(WEEK.previous().dates()), "v2");
        assertThat(paymentOnlyDay.path("missingDates")).hasSize(1);
        assertThat(facts("v2", WEEK, paymentOnlyDay, WEDNESDAY_ZERO)).extracting(SalesReportSummaryFact::id).containsExactlyElementsOf(TOTALS);

        ObjectNode pointOnZeroDay = weekWithoutWednesday("v2");
        ((ArrayNode) pointOnZeroDay.path("currencies").path(0).path("dailyNetSales")).insertObject(2).put("date", "2026-11-25").put("netAmount", 0);
        assertThat(facts("v2", WEEK, pointOnZeroDay, WEDNESDAY_ZERO)).extracting(SalesReportSummaryFact::id).containsExactlyElementsOf(TOTALS);
    }

    @Test
    @DisplayName("직전 기간에 기록이 없는 날이 있으면 직전 기간 전체가 확인됐을 때만 증감을 후보로 만든다")
    void comparesOnlyWithAConfirmedPreviousPeriod() {
        var previous = summaries(WEEK.previous().dates().subList(0, 6));
        ObjectNode snapshot = content(WEEK, summaries(WEEK.dates()), List.of(), previous, "v2");
        assertThat(snapshot.path("previousMissingDateCount").intValue()).isEqualTo(1);

        assertThat(facts("v2", WEEK, snapshot, SalesReportZeroSales.NONE)).extracting(SalesReportSummaryFact::id).containsExactlyElementsOf(TOTALS);
        assertThat(facts("v2", WEEK, snapshot, new SalesReportZeroSales(List.of(), true))).extracting(SalesReportSummaryFact::text)
            .contains("저장 집계 기준 KRW 직전 기간 대비 순매출 증감액은 1,000원입니다.");
    }

    @Test
    @DisplayName("확인한 근거가 있을 때만 결과 v2에 날짜와 직전 기간 확인 여부를 남기고 조회는 그 근거로 대조한다")
    void storesTheEvidenceUsedForTheSummary() {
        ObjectNode snapshot = weekWithoutWednesday("v2");
        String result = write(snapshot, WEDNESDAY_ZERO);

        assertThat(mapper.readTree(result)).isEqualTo(mapper.readTree("""
            {"version":"v2","parentJobId":"102","reportId":"101","zeroSalesDates":["2026-11-25"],"previousPeriodConfirmed":false,
             "lines":["저장 집계 기준 KRW 결제 주문 수는 6건입니다.","저장 집계 기준 KRW 순매출은 6,000원입니다.",
                      "저장 집계 기준 KRW 직전 기간 대비 순매출 증감액은 -1,000원입니다."]}
            """));
        SalesReportStoredSummary stored = summaries.readResult(JOB_ID, REPORT_ID, result).orElseThrow();
        assertThat(stored.zeroSales()).isEqualTo(WEDNESDAY_ZERO);
        assertThat(summaries.matchesSnapshot(stored, detail(snapshot))).isTrue();

        ObjectNode anotherMissingDay = snapshot.deepCopy();
        anotherMissingDay.putArray("missingDates").add("2026-11-26");
        assertThat(summaries.matchesSnapshot(stored, detail(anotherMissingDay))).isFalse();
        assertThat(summaries.matchesSnapshot(new SalesReportStoredSummary(stored.lines(), SalesReportZeroSales.NONE), detail(snapshot))).isFalse();
    }

    @Test
    @DisplayName("근거가 필요 없으면 지금과 같은 v1 칸만 저장하고 기존 v1 결과도 그대로 읽는다")
    void keepsTheExistingResultVersionWithoutEvidence() {
        ObjectNode snapshot = content(WEEK, summaries(WEEK.dates()), List.of(), summaries(WEEK.previous().dates()), "v2");
        String existing = """
            {"version":"v1","parentJobId":"102","reportId":"101",
             "lines":["저장 집계 기준 KRW 결제 주문 수는 7건입니다.","저장 집계 기준 KRW 순매출은 7,000원입니다.",
                      "저장 집계 기준 KRW 직전 기간 대비 순매출 증감액은 0원입니다."]}
            """;

        assertThat(mapper.readTree(write(snapshot, SalesReportZeroSales.NONE))).isEqualTo(mapper.readTree(existing));
        SalesReportStoredSummary stored = summaries.readResult(JOB_ID, REPORT_ID, existing).orElseThrow();
        assertThat(stored.zeroSales()).isEqualTo(SalesReportZeroSales.NONE);
        assertThat(summaries.matchesSnapshot(stored, detail(snapshot))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown field", "no dates", "no confirmation", "dates not array", "numeric date", "invalid date", "text confirmation", "no evidence",
        "v1 with evidence", "v3", "no lines", "another report"})
    @DisplayName("v2 칸이 하나라도 다르면 요약을 읽지 않는다")
    void rejectsMalformedZeroSalesResults(String broken) {
        var root = (ObjectNode) mapper.readTree(write(weekWithoutWednesday("v2"), WEDNESDAY_ZERO));
        switch (broken) {
            case "unknown field" -> root.put("note", "x");
            case "no dates" -> root.remove("zeroSalesDates");
            case "no confirmation" -> root.remove("previousPeriodConfirmed");
            case "dates not array" -> root.put("zeroSalesDates", "2026-11-25");
            case "numeric date" -> root.putArray("zeroSalesDates").add(20261125);
            case "invalid date" -> root.putArray("zeroSalesDates").add("2026-11-31");
            case "text confirmation" -> root.put("previousPeriodConfirmed", "false");
            case "no evidence" -> root.putArray("zeroSalesDates");
            case "v1 with evidence" -> root.put("version", "v1");
            case "v3" -> root.put("version", "v3");
            case "no lines" -> root.putArray("lines");
            case "another report" -> root.put("reportId", "999");
            default -> throw new IllegalArgumentException(broken);
        }
        assertThat(summaries.readResult(JOB_ID, REPORT_ID, mapper.writeValueAsString(root))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"dates", "previous confirmation", "duplicated date"})
    @DisplayName("형식은 맞아도 근거를 바꾼 v2는 스냅숏 대조에서 버린다")
    void rejectsTamperedEvidence(String tampered) {
        ObjectNode snapshot = weekWithoutWednesday("v2");
        var root = (ObjectNode) mapper.readTree(write(snapshot, WEDNESDAY_ZERO));
        switch (tampered) {
            case "dates" -> root.putArray("zeroSalesDates").add("2026-11-24");
            case "previous confirmation" -> root.put("previousPeriodConfirmed", true);
            case "duplicated date" -> root.putArray("zeroSalesDates").add("2026-11-25").add("2026-11-25");
            default -> throw new IllegalArgumentException(tampered);
        }
        SalesReportStoredSummary stored = summaries.readResult(JOB_ID, REPORT_ID, mapper.writeValueAsString(root)).orElseThrow();
        assertThat(summaries.matchesSnapshot(stored, detail(snapshot))).isFalse();
    }

    private String write(ObjectNode snapshot, SalesReportZeroSales zeroSales) {
        return summaries.writeResult(JOB_ID, REPORT_ID, facts("v2", WEEK, snapshot, zeroSales), SELECTED, zeroSales).orElseThrow();
    }

    private List<SalesReportSummaryFact> facts(String version, SalesReportPeriod period, ObjectNode snapshot, SalesReportZeroSales zeroSales) {
        return summaries.facts(new SalesReport(REPORT_ID, period, SalesReport.Source.SCHEDULED, JOB_ID, version, mapper.writeValueAsString(snapshot),
            GENERATED_AT), zeroSales);
    }

    private SalesReportInfo detail(ObjectNode snapshot) {
        return new SalesReportInfo(REPORT_ID, WEEK.type(), WEEK.startDate(), WEEK.endDate(), SalesReport.Source.SCHEDULED, JOB_ID, "v2", GENERATED_AT,
            snapshot, List.of());
    }

    private ObjectNode weekWithoutWednesday(String version) {
        return content(WEEK, summaries(daysExcept(WEDNESDAY)), List.of(), summaries(WEEK.previous().dates()), version);
    }

    private ObjectNode content(SalesReportPeriod period, List<SalesDailyRowsQueryResult.Summary> current,
                               List<SalesDailyRowsQueryResult.PaymentMethod> payments, List<SalesDailyRowsQueryResult.Summary> previous, String version) {
        var rows = new SalesDailyRowsQueryResult(current, List.of(), payments, List.of());
        return (ObjectNode) mapper.readTree(mapper.writeValueAsString(
            SalesReportContent.assemble(period, ZoneId.of("Asia/Seoul"), rows, previous, version.equals("v2"))));
    }

    private static List<LocalDate> daysExcept(LocalDate... excluded) {
        return WEEK.dates().stream().filter(date -> !List.of(excluded).contains(date)).toList();
    }

    private static List<SalesDailyRowsQueryResult.Summary> summaries(List<LocalDate> dates) {
        return dates.stream().map(date -> summary(date, "KRW", 1000)).toList();
    }

    private static SalesDailyRowsQueryResult.Summary summary(LocalDate date, String currency, long amount) {
        return new SalesDailyRowsQueryResult.Summary(date, currency, "DOMESTIC", 1, amount, 0, amount, 0, 0, "v1");
    }
}
