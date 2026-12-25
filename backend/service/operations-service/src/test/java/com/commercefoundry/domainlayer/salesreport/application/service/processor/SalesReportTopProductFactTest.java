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
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class SalesReportTopProductFactTest {

    private static final long REPORT_ID = 101;
    private static final long JOB_ID = 102;
    private static final long PRODUCT_ID = 7_770_001;
    private static final Instant GENERATED_AT = Instant.parse("2026-11-28T22:00:00Z");
    private static final SalesReportPeriod DAY = SalesReportPeriod.containing(SalesReportPeriod.Type.DAILY, LocalDate.of(2026, 11, 28));

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final SalesReportSummaryProcessor summaries = new SalesReportSummaryProcessor(mapper, true);

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"KRW | 120000 | 120,000원", "USD | 12345 | 123.45달러"})
    @DisplayName("통화별 1위 상품의 이름은 서버 문장에만 있고 모델 근거에는 수량과 금액만 있다")
    void keepsTheProductNameOutOfTheEvidence(String currency, long amount, String money) {
        var facts = summaries.facts(report(assembled(currency, "합성상품", amount)), SalesReportZeroSales.NONE);

        assertThat(facts).filteredOn(fact -> fact.id().equals(currency + "_TOP_PRODUCT")).singleElement().satisfies(fact -> {
            assertThat(fact.text()).isEqualTo("저장 집계 기준 " + currency + " 상품 주문 금액(환불 차감 전) 1위는 ‘합성상품’(3개, " + money + ")입니다.");
            assertThat(fact.evidence()).isEqualTo("저장 집계 기준 " + currency
                + " 상품 주문 금액(환불 차감 전) 1위 상품의 이름을 알리는 문장입니다. 그 상품은 3개, " + money + "입니다.");
        });
        assertThat(facts).allSatisfy(fact -> assertThat(fact.candidate().toString()).doesNotContain("합성상품", Long.toString(PRODUCT_ID)));
        assertThat(facts).filteredOn(fact -> !fact.id().endsWith("_TOP_PRODUCT")).hasSizeGreaterThanOrEqualTo(4)
            .allSatisfy(fact -> assertThat(fact.evidence()).isEqualTo(fact.text()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"no truncated dates", "truncated date", "no products", "products not array", "zero amount", "negative amount", "zero quantity",
        "negative quantity", "tie", "larger second", "missing name", "blank name", "invisible name", "numeric name", "text amount", "text quantity",
        "wrong rank", "broken second"})
    @DisplayName("1위가 하나로 확인되지 않으면 상품 후보만 빠지고 통화 합계 후보는 남는다")
    void dropsOnlyTheProductCandidate(String broken) {
        ObjectNode root = mapper.valueToTree(assembled("KRW", "합성상품", 120_000));
        var section = (ObjectNode) root.path("currencies").path(0);
        var top = (ObjectNode) section.path("topProducts").path(0);
        var second = (ObjectNode) section.path("topProducts").path(1);
        switch (broken) {
            case "no truncated dates" -> root.remove("truncatedDates");
            case "truncated date" -> root.putArray("truncatedDates").add("2026-11-28");
            case "no products" -> section.putArray("topProducts");
            case "products not array" -> section.putObject("topProducts");
            case "zero amount" -> top.put("lineAmount", 0);
            case "negative amount" -> top.put("lineAmount", -1);
            case "zero quantity" -> top.put("quantity", 0);
            case "negative quantity" -> top.put("quantity", -1);
            case "tie" -> second.put("lineAmount", 120_000);
            case "larger second" -> second.put("lineAmount", 120_001);
            case "missing name" -> top.remove("productName");
            case "blank name" -> top.put("productName", " \t\n ");
            case "invisible name" -> top.put("productName", "\u200b\u202e\u0000");
            case "numeric name" -> top.put("productName", 1);
            case "text amount" -> top.put("lineAmount", "120000");
            case "text quantity" -> top.put("quantity", "3");
            case "wrong rank" -> top.put("rank", 2);
            case "broken second" -> second.remove("lineAmount");
            default -> throw new IllegalArgumentException(broken);
        }

        assertThat(summaries.facts(report(root), SalesReportZeroSales.NONE)).extracting(SalesReportSummaryFact::id)
            .contains("KRW_ORDER_COUNT", "KRW_GROSS_AMOUNT", "KRW_REFUNDED_AMOUNT", "KRW_NET_AMOUNT").doesNotContain("KRW_TOP_PRODUCT");
    }

    @Test
    @DisplayName("제어 문자와 양방향 서식 문자를 없애고 줄바꿈과 연속 공백은 한 칸으로 줄인다")
    void cleansTheProductName() {
        assertThat(displayedName("  합성\u202e상품\u2066\u200b\r\n\u2028  두\u0007번째\u00a0\u3000이름\u2069 ")).contains("합성상품 두번째 이름");
        assertThat(displayedName("가\ud83d나")).as("짝이 없는 서로게이트").contains("가나");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\u3164", "\u115f\u1160", "\uffa0 \u2800", "\u200b\u3164"})
    @DisplayName("빈칸으로 보이는 문자만 든 이름은 상품 후보를 만들지 않는다")
    void dropsNamesThatLookBlank(String blank) {
        assertThat(displayedName(blank)).isEmpty();
        assertThat(displayedName("합성" + blank + "상품")).get().asString().startsWith("합성").endsWith("상품").doesNotContain(blank.strip());
    }

    @Test
    @DisplayName("이름 안의 작은따옴표는 문장의 따옴표를 먼저 닫지 못한다")
    void keepsTheNameInsideItsQuotes() {
        assertThat(displayedName("‘합성’(999개)")).contains("'합성'(999개)");
    }

    @Test
    @DisplayName("이름은 40자에서 자르고 서로게이트 쌍은 나누지 않는다")
    void truncatesLongNamesWithoutSplittingSurrogates() {
        assertThat(displayedName("가".repeat(40))).contains("가".repeat(40));
        assertThat(displayedName("가".repeat(41))).contains("가".repeat(40) + "…");
        assertThat(displayedName("가".repeat(38) + "😀나")).contains("가".repeat(38) + "😀…");
        assertThat(displayedName("가".repeat(39) + "😀나")).contains("가".repeat(39) + "…");
    }

    @Test
    @DisplayName("가장 긴 이름과 long 최대 수량 · 금액도 문장 상한 안에 든다")
    void longestSentenceFitsTheLineLimit() {
        ObjectNode root = mapper.valueToTree(assembled("USD", "가".repeat(100), 120_000));
        ((ObjectNode) root.path("currencies").path(0).path("topProducts").path(0)).put("quantity", Long.MAX_VALUE).put("lineAmount", Long.MAX_VALUE);

        assertThat(topProduct(root)).get().satisfies(fact ->
            assertThat(fact.text().length()).isLessThanOrEqualTo(SalesReportSummaryProcessor.MAX_LINE_LENGTH));
    }

    @Test
    @DisplayName("조회는 저장 스냅숏에서 같은 문장을 다시 만들고 이름이 다르면 요약 전체를 버린다")
    void rebuildsTheSameSentenceFromTheStoredSnapshot() {
        ObjectNode saved = mapper.valueToTree(assembled("KRW", "합성\u202e상품 " + "가".repeat(33) + "😀나", 120_000));
        var facts = summaries.facts(report(saved), SalesReportZeroSales.NONE);
        String result = summaries.writeResult(JOB_ID, REPORT_ID, facts, List.of("KRW_TOP_PRODUCT", "KRW_NET_AMOUNT", "KRW_ORDER_COUNT"),
            SalesReportZeroSales.NONE).orElseThrow();
        SalesReportStoredSummary stored = summaries.readResult(JOB_ID, REPORT_ID, result).orElseThrow();
        assertThat(stored.lines().getFirst()).contains("‘합성상품 ");
        assertThat(summaries.matchesSnapshot(stored, detail(saved))).isTrue();

        ObjectNode renamed = saved.deepCopy();
        ((ObjectNode) renamed.path("currencies").path(0).path("topProducts").path(0)).put("productName", "다른상품");
        assertThat(summaries.matchesSnapshot(stored, detail(renamed))).isFalse();
    }

    private Optional<String> displayedName(String productName) {
        ObjectNode root = mapper.valueToTree(assembled("KRW", "합성상품", 120_000));
        ((ObjectNode) root.path("currencies").path(0).path("topProducts").path(0)).put("productName", productName);
        // JSON 문자열을 거치면 짝이 없는 서로게이트가 바뀌므로 트리를 바로 읽는다.
        return SalesReportTopProductFact.from(root.path("truncatedDates"), "KRW", root.path("currencies").path(0).path("topProducts"))
            .map(fact -> fact.text().substring(fact.text().indexOf('‘') + 1, fact.text().indexOf('’')));
    }

    private Optional<SalesReportSummaryFact> topProduct(ObjectNode root) {
        return summaries.facts(report(root), SalesReportZeroSales.NONE).stream().filter(fact -> fact.id().endsWith("_TOP_PRODUCT")).findFirst();
    }

    private SalesReport report(Object content) {
        return new SalesReport(REPORT_ID, DAY, SalesReport.Source.SCHEDULED, JOB_ID, "v2", mapper.writeValueAsString(content), GENERATED_AT);
    }

    private SalesReportInfo detail(ObjectNode snapshot) {
        return new SalesReportInfo(REPORT_ID, DAY.type(), DAY.startDate(), DAY.endDate(), SalesReport.Source.SCHEDULED, JOB_ID, "v2", GENERATED_AT,
            mapper.readTree(mapper.writeValueAsString(snapshot)), List.of());
    }

    private static SalesReportContent assembled(String currency, String productName, long amount) {
        LocalDate date = DAY.startDate();
        var summary = new SalesDailyRowsQueryResult.Summary(date, currency, "DOMESTIC", 2, 200_000, 0, 200_000, 0, 0, "v1");
        var products = List.of(
            new SalesDailyRowsQueryResult.ProductTotal(currency, PRODUCT_ID, productName, null, null, 3, amount, 2, date),
            new SalesDailyRowsQueryResult.ProductTotal(currency, PRODUCT_ID + 1, "둘째상품", null, null, 9, amount - 1, 2, date));
        return SalesReportContent.assemble(DAY, ZoneId.of("Asia/Seoul"), new SalesDailyRowsQueryResult(List.of(summary), products, List.of(), List.of()),
            List.of(), true);
    }
}
