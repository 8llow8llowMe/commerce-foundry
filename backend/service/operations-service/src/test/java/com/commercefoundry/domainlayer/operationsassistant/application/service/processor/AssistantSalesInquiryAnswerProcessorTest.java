package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.tuple;

import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Answer;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Evidence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Kind;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.PeriodCode;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Row;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.UnsupportedReason;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesInquiryInterpretation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesInquiryInterpretation.Period;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesInquiryInterpretation.Tool;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesRangeTotals;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesRangeTotals.CategoryTotal;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesRangeTotals.CurrencyTotal;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesRangeTotals.ProductTotal;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** 해석 → 기간 · 답 · 문구. 모든 값은 가짜다. */
class AssistantSalesInquiryAnswerProcessorTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    /** 수요일 */
    private static final LocalDate ASKED_ON = LocalDate.of(2026, 12, 30);
    private static final LocalDate MISSING = LocalDate.of(2026, 12, 2);

    private final AssistantSalesInquiryAnswerProcessor processor = new AssistantSalesInquiryAnswerProcessor();

    // ── 기간 ────────────────────────────────────────────────

    @ParameterizedTest(name = "{0} 을 {1} 에 물으면 {2} ~ {3}")
    @CsvSource({
        "YESTERDAY,    2026-12-30, 2026-12-29, 2026-12-29, false",
        "YESTERDAY,    2027-01-01, 2026-12-31, 2026-12-31, false",
        "THIS_WEEK,    2026-12-30, 2026-12-28, 2026-12-29, true",
        "THIS_WEEK,    2027-01-03, 2026-12-28, 2027-01-02, true",
        "LAST_WEEK,    2026-12-28, 2026-12-21, 2026-12-27, false",
        "LAST_WEEK,    2027-01-03, 2026-12-21, 2026-12-27, false",
        "THIS_MONTH,   2026-12-30, 2026-12-01, 2026-12-29, true",
        "THIS_MONTH,   2026-12-31, 2026-12-01, 2026-12-30, true",
        "LAST_MONTH,   2027-01-01, 2026-12-01, 2026-12-31, false",
        "LAST_MONTH,   2028-03-31, 2028-02-01, 2028-02-29, false",
        "LAST_7_DAYS,  2026-12-30, 2026-12-23, 2026-12-29, false",
        "LAST_30_DAYS, 2026-12-30, 2026-11-30, 2026-12-29, false"
    })
    @DisplayName("상대 기간은 접수한 날을 기준으로 계산하고, 주는 월요일에 시작하며, 어제를 넘는 종료일은 어제로 줄인다")
    void resolvesRelativePeriods(Period period, LocalDate askedOn, LocalDate start, LocalDate end, boolean clamped) {
        var plan = processor.plan(interpret(Tool.NET_SALES, period, null, null, null), askedOn, ZONE);

        assertThat(plan.unsupported()).isNull();
        assertThat(plan.period()).extracting("code", "startDate", "endDate", "zone", "clamped")
            .containsExactly(PeriodCode.valueOf(period.name()), start, end, ZONE, clamped);
    }

    @ParameterizedTest(name = "{0} ~ {1}")
    @CsvSource({
        "2026-12-01, 2026-12-07, 2026-12-07, false",
        "2026-12-29, 2026-12-29, 2026-12-29, false",
        "2026-12-01, 2026-12-30, 2026-12-29, true",
        "2026-12-01, 2026-12-31, 2026-12-29, true",
        "2026-10-01, 2026-10-31, 2026-10-31, false",
        "2026-11-29, 9999-12-31, 2026-12-29, true"
    })
    @DisplayName("직접 지정한 기간은 31일까지 받고, 미래로 걸친 종료일은 어제로 줄인 뒤 길이를 본다")
    void acceptsExplicitRangesUpToThirtyOneDays(LocalDate start, LocalDate end, LocalDate resolvedEnd, boolean clamped) {
        var plan = processor.plan(range(Tool.TOP_PRODUCTS, start, end), ASKED_ON, ZONE);

        assertThat(plan.unsupported()).isNull();
        assertThat(plan.kind()).isEqualTo(Kind.TOP_PRODUCTS);
        assertThat(plan.period()).extracting("startDate", "endDate", "clamped").containsExactly(start, resolvedEnd, clamped);
    }

    @ParameterizedTest(name = "{0} ~ {1} → {2}")
    @CsvSource({
        "2026-12-07, 2026-12-01, PERIOD_INVALID",
        "2026-12-30, 2026-12-30, PERIOD_NOT_STARTED",
        "2027-01-01, 2027-01-31, PERIOD_NOT_STARTED",
        "2026-11-28, 2026-12-29, PERIOD_TOO_LONG",
        "2025-01-01, 2026-02-04, PERIOD_TOO_LONG",
        "0001-01-01, 9999-12-31, PERIOD_TOO_LONG"
    })
    @DisplayName("받을 수 없는 기간은 실패가 아니라 답할 수 없는 질문이다 — 400일 범위를 받아도 읽지 않는다")
    void answersUnusableRangesAsUnsupported(LocalDate start, LocalDate end, UnsupportedReason reason) {
        var plan = processor.plan(range(Tool.NET_SALES, start, end), ASKED_ON, ZONE);

        assertThat(plan.unsupported().unsupportedReason()).isEqualTo(reason);
        assertThat(plan.period()).isNull();
        // 기간을 이해했는데 길어서 거절한 때만 무엇으로 이해했는지 돌려준다
        if (reason == UnsupportedReason.PERIOD_TOO_LONG) {
            assertThat(plan.unsupported().period().startDate()).isEqualTo(start);
            assertThat(processor.text(plan.unsupported())).isEqualTo("한 번에 31일까지만 답할 수 있습니다. " + start + " ~ " + plan.unsupported().period().endDate() + " 기간으로 이해했습니다. 기간을 나눠 물어봐 주세요.");
        } else {
            assertThat(plan.unsupported().period()).isNull();
        }
    }

    @Test
    @DisplayName("이번 주 월요일 · 이번 달 1일에는 끝난 날이 없어 PERIOD_NOT_STARTED, 기간을 말하지 않으면 PERIOD_REQUIRED 다")
    void hasNothingToReadOnTheFirstDayOfAPeriod() {
        assertThat(reason(Period.THIS_WEEK, LocalDate.of(2026, 12, 28))).isEqualTo(UnsupportedReason.PERIOD_NOT_STARTED);
        assertThat(reason(Period.THIS_MONTH, LocalDate.of(2027, 1, 1))).isEqualTo(UnsupportedReason.PERIOD_NOT_STARTED);
        assertThat(reason(Period.UNSPECIFIED, ASKED_ON)).isEqualTo(UnsupportedReason.PERIOD_REQUIRED);
    }

    @ParameterizedTest
    @EnumSource(value = AssistantSalesInquiryInterpretation.UnsupportedReason.class, names = "NONE", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("해석이 답할 수 없다고 한 이유는 같은 이름으로 답에 남는다")
    void keepsTheInterpretedReason(AssistantSalesInquiryInterpretation.UnsupportedReason reason) {
        var plan = processor.plan(new AssistantSalesInquiryInterpretation(Tool.UNSUPPORTED, reason, Period.LAST_MONTH, null, null, null), ASKED_ON, ZONE);

        assertThat(plan.unsupported()).isEqualTo(Answer.unsupported(UnsupportedReason.valueOf(reason.name()), null));
        assertThat(plan.unsupported().periodDays()).isNull();
        assertThat(plan.unsupported().recordedDays()).isNull();
    }

    @ParameterizedTest
    @EnumSource(UnsupportedReason.class)
    @DisplayName("답할 수 없는 질문의 문구는 이유마다 있고 내부 코드를 쓰지 않는다")
    void explainsEveryUnsupportedReasonInPlainKorean(UnsupportedReason reason) {
        String text = processor.text(Answer.unsupported(reason, null));

        assertThat(text).isNotBlank().doesNotContainPattern("[A-Z_]{3,}").doesNotContain("null");
        assertThat(processor.notices(Answer.unsupported(reason, null))).isEmpty();
    }

    // ── 답 ─────────────────────────────────────────────────

    @Test
    @DisplayName("순매출은 통화별로 따로 답하고, 취소와 환불을 뺀 금액임을 밝힌다")
    void answersNetSalesPerCurrency() {
        var answer = answer(Tool.NET_SALES, null, totals(List.of(), List.of(), krw(1_234_000, 12), usd(1_234_567, 3)));

        assertThat(answer.evidence()).isEqualTo(Evidence.AVAILABLE);
        assertThat(answer.periodDays()).isEqualTo(7);
        assertThat(answer.recordedDays()).isEqualTo(7);
        assertThat(answer.currencies()).extracting("currency", "netSales", "orderCount", "rows")
            .containsExactly(tuple(CurrencyCode.KRW, 1_234_000L, 12L, List.of()), tuple(CurrencyCode.USD, 1_234_567L, 3L, List.of()));
        assertThat(processor.text(answer))
            .isEqualTo("2026-12-01 ~ 2026-12-07의 순매출은 1,234,000원(주문 12건), 12,345.67달러(주문 3건)입니다. 취소와 환불을 뺀 금액입니다.");
        assertThat(processor.notices(answer)).containsExactly(AssistantSalesInquiryAnswerProcessor.NOTICE_COHORT);
    }

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource(delimiter = '|', value = {
        "KRW | -18000 | -18,000원", "KRW | 0 | 0원", "USD | -5 | -0.05달러", "USD | 9007199254740993 | 90,071,992,547,409.93달러"
    })
    @DisplayName("금액은 음수 · 0 · 2^53 을 넘는 센트도 정확히 쓴다")
    void formatsMinorUnitsExactly(CurrencyCode currency, long amount, String expected) {
        var answer = answer(Tool.NET_SALES, currency, totals(List.of(), List.of(), new CurrencyTotal(currency, amount, 1, List.of(), List.of())));

        assertThat(processor.text(answer)).contains("순매출은 " + expected + "(주문 1건)");
    }

    @Test
    @DisplayName("기록이 없는 날이 있으면 기록이 있는 날 수를 밝히고, 어제로 줄인 기간은 안내한다")
    void explainsMissingDatesAndClampedPeriods() {
        var plan = processor.plan(interpret(Tool.NET_SALES, Period.THIS_MONTH, null, null, null), LocalDate.of(2026, 12, 8), ZONE);
        var answer = processor.answer(plan, totals(List.of(MISSING), List.of(MISSING), krw(1000, 1)));

        assertThat(answer.evidence()).isEqualTo(Evidence.PARTIAL);
        assertThat(answer.recordedDays()).isEqualTo(6);
        assertThat(answer.missingDates()).containsExactly(MISSING);
        assertThat(answer.truncatedDates()).as("순매출은 상품 행이 잘려도 온전하다").isEmpty();
        assertThat(processor.text(answer)).startsWith("2026-12-01 ~ 2026-12-07 중 매출 기록이 있는 6일의 순매출은 1,000원");
        assertThat(processor.notices(answer)).containsExactly(AssistantSalesInquiryAnswerProcessor.NOTICE_CLAMPED,
            AssistantSalesInquiryAnswerProcessor.NOTICE_MISSING_DATES, AssistantSalesInquiryAnswerProcessor.NOTICE_COHORT);
    }

    @Test
    @DisplayName("기록이 없으면 0 이 아니라 기록 없음이고, 요청한 통화만 없을 때도 그 통화를 밝힌다")
    void doesNotTurnMissingRecordsIntoZero() {
        var allMissing = LocalDate.of(2026, 12, 1).datesUntil(LocalDate.of(2026, 12, 8)).toList();
        var nothing = answer(Tool.NET_SALES, null, totals(allMissing, List.of()));
        var noDollars = answer(Tool.CATEGORY_SALES, CurrencyCode.USD, totals(List.of(), List.of(), krw(1000, 1)));

        assertThat(nothing.evidence()).isEqualTo(Evidence.EMPTY);
        assertThat(nothing.currencies()).isEmpty();
        assertThat(nothing.recordedDays()).isZero();
        assertThat(processor.text(nothing)).isEqualTo("2026-12-01 ~ 2026-12-07의 매출 기록이 없습니다. 매출이 없었거나 아직 집계되지 않았습니다.");
        assertThat(processor.notices(nothing)).isEmpty();
        assertThat(noDollars.evidence()).isEqualTo(Evidence.EMPTY);
        // 모든 날이 집계됐으므로 "아직 집계되지 않았습니다" 를 붙이지 않는다
        assertThat(noDollars.recordedDays()).isEqualTo(7);
        assertThat(processor.text(noDollars)).isEqualTo("2026-12-01 ~ 2026-12-07의 달러 상품 매출 기록이 없습니다.");
        assertThat(processor.text(answer(Tool.NET_SALES, CurrencyCode.USD, totals(List.of(), List.of(), krw(1000, 1)))))
            .isEqualTo("2026-12-01 ~ 2026-12-07의 달러 매출 기록이 없습니다.");
        assertThat(processor.text(answer(Tool.NET_SALES, CurrencyCode.USD, totals(List.of(LocalDate.of(2026, 12, 7)), List.of(), krw(1000, 1)))))
            .isEqualTo("2026-12-01 ~ 2026-12-07의 달러 매출 기록이 없습니다. 매출이 없었거나 아직 집계되지 않았습니다.");
    }

    @Test
    @DisplayName("통화를 정하면 그 통화만 답한다")
    void filtersByTheRequestedCurrency() {
        var answer = answer(Tool.NET_SALES, CurrencyCode.USD, totals(List.of(), List.of(), krw(1000, 1), usd(250, 1)));

        assertThat(answer.currencies()).singleElement().satisfies(currency -> assertThat(currency.currency()).isEqualTo(CurrencyCode.USD));
        assertThat(processor.text(answer)).contains("2.50달러").doesNotContain("원(");
    }

    @Test
    @DisplayName("상품은 상위 5개를 주문 금액 기준으로 답하고, 환불을 빼지 않은 값임을 밝힌다")
    void answersTopProducts() {
        var products = IntStream.rangeClosed(1, 7).mapToObj(index -> new ProductTotal(index == 2 ? "" : "합성 상품 " + index, 10 - index, 80_000 - index * 10_000L)).toList();
        var answer = answer(Tool.TOP_PRODUCTS, null, totals(List.of(), List.of(), new CurrencyTotal(CurrencyCode.KRW, 5000, 9, products, List.of())));

        assertThat(answer.currencies()).singleElement().satisfies(currency -> {
            assertThat(currency.netSales()).isNull();
            assertThat(currency.orderCount()).isNull();
            assertThat(currency.rows()).hasSize(5).startsWith(new Row(1, "합성 상품 1", 9, 70_000), new Row(2, "이름 없는 상품", 8, 60_000));
        });
        assertThat(processor.text(answer)).isEqualTo("2026-12-01 ~ 2026-12-07의 상품별 주문 금액입니다. 원화 1위는 ‘합성 상품 1’(9개, 70,000원)입니다. "
            + "환불을 빼지 않은 주문 금액 기준입니다.");
        assertThat(processor.notices(answer)).containsExactly(AssistantSalesInquiryAnswerProcessor.NOTICE_PRODUCT_NAME,
            AssistantSalesInquiryAnswerProcessor.NOTICE_COHORT);
    }

    @Test
    @DisplayName("카테고리는 상위 10개이고 분류 없는 상품은 미분류 한 줄이다")
    void answersCategoriesWithTheUnclassifiedRow() {
        var categories = IntStream.rangeClosed(1, 12)
            .mapToObj(index -> new CategoryTotal(index == 2 ? "" : "합성 분류 " + index, index != 2, 1, 13_000 - index * 1000L)).toList();
        var answer = answer(Tool.CATEGORY_SALES, null, totals(List.of(), List.of(), new CurrencyTotal(CurrencyCode.USD, 0, 0, List.of(), categories)));

        assertThat(answer.currencies().getFirst().rows()).hasSize(10).extracting(Row::name).startsWith("합성 분류 1", "미분류", "합성 분류 3");
        assertThat(processor.text(answer)).contains("카테고리별 주문 금액입니다. 달러 1위는 ‘합성 분류 1’(1개, 120.00달러)입니다.", "환불을 빼지 않은");
        assertThat(processor.notices(answer)).contains(AssistantSalesInquiryAnswerProcessor.NOTICE_CATEGORY);
    }

    @Test
    @DisplayName("1위 금액이 같으면 하나로 정하지 않고, 금액이 있는 항목이 없으면 그렇게 말한다. 표는 그대로 준다")
    void doesNotNameASingleWinnerOnATie() {
        var tie = answer(Tool.TOP_PRODUCTS, null, totals(List.of(), List.of(), new CurrencyTotal(CurrencyCode.KRW, 0, 0,
            List.of(new ProductTotal("가", 2, 5000), new ProductTotal("나", 1, 5000)), List.of())));
        var free = answer(Tool.TOP_PRODUCTS, null, totals(List.of(), List.of(),
            new CurrencyTotal(CurrencyCode.KRW, 0, 0, List.of(new ProductTotal("다", 2, 0)), List.of())));

        assertThat(processor.text(tie)).contains("원화 1위는 금액이 같은 항목이 있어 하나로 정하지 않았습니다.").doesNotContain("‘가’", "‘나’");
        assertThat(tie.currencies().getFirst().rows()).hasSize(2);
        assertThat(processor.text(free)).contains("원화는 주문 금액이 있는 항목이 없습니다.").doesNotContain("‘다’");
    }

    @Test
    @DisplayName("상품 행이 잘린 날이 있으면 순위를 내지 않는다")
    void refusesRankingsOverTruncatedDays() {
        var truncated = LocalDate.of(2026, 12, 3);
        var totals = totals(List.of(MISSING), List.of(truncated),
            new CurrencyTotal(CurrencyCode.KRW, 1000, 1, List.of(new ProductTotal("숨길 이름", 1, 1000)), List.of(new CategoryTotal("숨길 분류", true, 1, 1000))));

        for (Tool tool : List.of(Tool.TOP_PRODUCTS, Tool.CATEGORY_SALES)) {
            var answer = answer(tool, null, totals);
            assertThat(answer.evidence()).isEqualTo(Evidence.TRUNCATED);
            assertThat(answer.truncatedDates()).containsExactly(truncated);
            assertThat(answer.currencies()).singleElement().satisfies(currency -> assertThat(currency.rows()).isEmpty());
            assertThat(processor.text(answer)).contains("답하지 않았습니다").doesNotContain("숨길", "1위");
            assertThat(processor.notices(answer)).containsExactly(AssistantSalesInquiryAnswerProcessor.NOTICE_TRUNCATED);
        }
    }

    @Test
    @DisplayName("칸이 서로 맞지 않는 답은 만들 수 없다")
    void rejectsInconsistentAnswers() {
        var valid = answer(Tool.NET_SALES, null, totals(List.of(), List.of(), krw(1000, 1)));

        assertThatIllegalArgumentException().isThrownBy(() -> new Answer(Kind.TOP_PRODUCTS, null, valid.period(), Evidence.AVAILABLE, null,
            List.of(), List.of(), valid.currencies()));
        assertThatIllegalArgumentException().isThrownBy(() -> new Answer(Kind.NET_SALES, null, valid.period(), Evidence.EMPTY, null,
            List.of(), List.of(), valid.currencies()));
        assertThatIllegalArgumentException().isThrownBy(() -> new Answer(Kind.NET_SALES, null, valid.period(), Evidence.PARTIAL, null,
            List.of(), List.of(), valid.currencies()));
        assertThatIllegalArgumentException().isThrownBy(() -> new Answer(Kind.NET_SALES, UnsupportedReason.CHANNEL, valid.period(), Evidence.AVAILABLE, null,
            List.of(), List.of(), valid.currencies()));
        assertThatIllegalArgumentException().isThrownBy(() -> new Answer(Kind.NET_SALES, null, null, Evidence.AVAILABLE, null,
            List.of(), List.of(), valid.currencies()));
    }

    private Answer answer(Tool tool, CurrencyCode currency, SalesRangeTotals totals) {
        var interpretation = interpret(tool, Period.DATE_RANGE, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7), currency);
        return processor.answer(processor.plan(interpretation, ASKED_ON, ZONE), totals);
    }

    private UnsupportedReason reason(Period period, LocalDate askedOn) {
        return processor.plan(interpret(Tool.NET_SALES, period, null, null, null), askedOn, ZONE).unsupported().unsupportedReason();
    }

    private static AssistantSalesInquiryInterpretation range(Tool tool, LocalDate start, LocalDate end) {
        return interpret(tool, Period.DATE_RANGE, start, end, null);
    }

    private static AssistantSalesInquiryInterpretation interpret(Tool tool, Period period, LocalDate start, LocalDate end, CurrencyCode currency) {
        return new AssistantSalesInquiryInterpretation(tool, AssistantSalesInquiryInterpretation.UnsupportedReason.NONE, period, start, end, currency);
    }

    private static SalesRangeTotals totals(List<LocalDate> missing, List<LocalDate> truncated, CurrencyTotal... currencies) {
        return new SalesRangeTotals(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7), List.of(currencies), missing, truncated);
    }

    private static CurrencyTotal krw(long netAmount, long orderCount) {
        return new CurrencyTotal(CurrencyCode.KRW, netAmount, orderCount, List.of(), List.of());
    }

    private static CurrencyTotal usd(long netAmount, long orderCount) {
        return new CurrencyTotal(CurrencyCode.USD, netAmount, orderCount, List.of(), List.of());
    }
}
