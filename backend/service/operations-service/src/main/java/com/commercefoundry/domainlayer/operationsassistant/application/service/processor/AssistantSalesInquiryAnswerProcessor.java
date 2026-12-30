package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Answer;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.AnswerPeriod;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.CurrencyAnswer;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Evidence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Kind;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.PeriodCode;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Row;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.UnsupportedReason;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesInquiryInterpretation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesInquiryInterpretation.Tool;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesRangeTotals;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesRangeTotals.CurrencyTotal;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.springframework.stereotype.Component;

/**
 * 매출 문장 문의의 계산 — 해석을 조회 계획으로, 집계를 답으로, 답을 고정 문구로 바꾼다. 외부 호출 · 저장소 · 시각을 쓰지 않는다.
 * 모델에서 온 값은 집계 종류 · 기간 · 통화뿐이고 숫자와 이름은 모두 {@link SalesRangeTotals} 에서 온다.
 */
@Component
public class AssistantSalesInquiryAnswerProcessor {

    /** 한 번에 읽는 날짜 수 상한. 월간 매출 리포트가 읽는 가장 긴 범위와 같다. */
    static final int MAX_PERIOD_DAYS = 31;
    static final int MAX_PRODUCT_ROWS = 5;
    static final int MAX_CATEGORY_ROWS = 10;

    static final String NOTICE_CLAMPED = "아직 끝나지 않은 날은 빼고, 질문한 날의 전날까지 계산했습니다.";
    static final String NOTICE_COHORT = "결제한 날 기준으로 셉니다. 나중에 취소 · 반품이 생기거나 다시 집계하면 값이 달라질 수 있습니다.";
    static final String NOTICE_MISSING_DATES = "매출 기록이 없는 날짜가 있습니다. 매출이 없었거나 아직 집계되지 않은 날입니다.";
    static final String NOTICE_PRODUCT_NAME = "상품 이름은 집계할 때의 이름입니다.";
    static final String NOTICE_CATEGORY = "카테고리는 집계할 때 상품이 속한 가장 위 카테고리입니다.";
    static final String NOTICE_TRUNCATED = "순매출은 상품이 많은 날에도 모두 집계되므로 따로 물어볼 수 있습니다.";
    private static final String BASIS_GROSS = "환불을 빼지 않은 주문 금액 기준입니다.";
    private static final String BASIS_NET = "취소와 환불을 뺀 금액입니다.";
    private static final String NAMELESS_PRODUCT = "이름 없는 상품";
    private static final String NAMELESS_CATEGORY = "이름 없는 카테고리";
    private static final String UNCLASSIFIED = "미분류";

    /**
     * 조회 계획. 답할 수 없으면 {@code unsupported} 만, 답할 수 있으면 나머지가 있다.
     *
     * @param currency 질문이 통화를 정하지 않았으면 null — 기록이 있는 통화를 모두 답한다
     */
    public record Plan(Answer unsupported, Kind kind, AnswerPeriod period, CurrencyCode currency) {
    }

    /** 기간을 {@code askedOn}(접수한 날, 매장 시간대) 기준 날짜로 바꾸고 답할 수 있는지 판정한다. 어제까지만 집계가 있으므로 종료일은 어제로 줄인다. */
    public Plan plan(AssistantSalesInquiryInterpretation interpretation, LocalDate askedOn, ZoneId zone) {
        if (interpretation.tool() == Tool.UNSUPPORTED) {
            return unsupported(UnsupportedReason.valueOf(interpretation.unsupportedReason().name()), null);
        }
        LocalDate yesterday = askedOn.minusDays(1);
        LocalDate monday = askedOn.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate firstOfMonth = askedOn.withDayOfMonth(1);
        LocalDate start;
        LocalDate end;
        switch (interpretation.period()) {
            case YESTERDAY -> {
                start = yesterday;
                end = yesterday;
            }
            case THIS_WEEK -> {
                start = monday;
                end = monday.plusDays(6);
            }
            case LAST_WEEK -> {
                start = monday.minusDays(7);
                end = monday.minusDays(1);
            }
            case THIS_MONTH -> {
                start = firstOfMonth;
                end = askedOn.with(TemporalAdjusters.lastDayOfMonth());
            }
            case LAST_MONTH -> {
                start = firstOfMonth.minusMonths(1);
                end = firstOfMonth.minusDays(1);
            }
            case LAST_7_DAYS -> {
                start = askedOn.minusDays(7);
                end = yesterday;
            }
            case LAST_30_DAYS -> {
                start = askedOn.minusDays(30);
                end = yesterday;
            }
            case DATE_RANGE -> {
                start = interpretation.startDate();
                end = interpretation.endDate();
            }
            default -> {
                return unsupported(UnsupportedReason.PERIOD_REQUIRED, null);
            }
        }
        if (start.isAfter(end)) {
            return unsupported(UnsupportedReason.PERIOD_INVALID, null);
        }
        if (start.isAfter(yesterday)) {
            return unsupported(UnsupportedReason.PERIOD_NOT_STARTED, null);
        }
        boolean clamped = end.isAfter(yesterday);
        var period = new AnswerPeriod(PeriodCode.valueOf(interpretation.period().name()), start, clamped ? yesterday : end, zone, clamped);
        if (ChronoUnit.DAYS.between(period.startDate(), period.endDate()) >= MAX_PERIOD_DAYS) {
            return unsupported(UnsupportedReason.PERIOD_TOO_LONG, period);
        }
        return new Plan(null, Kind.valueOf(interpretation.tool().name()), period, interpretation.currency());
    }

    /** 계획한 범위의 집계에서 답을 만든다. 상품 행이 잘린 날이 있으면 순위를 내지 않고, 기록이 없으면 0 으로 답하지 않는다. */
    public Answer answer(Plan plan, SalesRangeTotals totals) {
        List<CurrencyTotal> requested = totals.currencies().stream()
            .filter(total -> plan.currency() == null || plan.currency() == total.currency()).toList();
        boolean truncated = plan.kind() != Kind.NET_SALES && !totals.truncatedDates().isEmpty();
        List<CurrencyAnswer> currencies = requested.stream().map(total -> currencyAnswer(plan.kind(), total, truncated))
            .filter(answer -> plan.kind() == Kind.NET_SALES || truncated || !answer.rows().isEmpty()).toList();
        Evidence evidence;
        if (truncated) {
            evidence = Evidence.TRUNCATED;
        } else if (currencies.isEmpty()) {
            evidence = Evidence.EMPTY;
        } else {
            evidence = totals.missingDates().isEmpty() ? Evidence.AVAILABLE : Evidence.PARTIAL;
        }
        return new Answer(plan.kind(), null, plan.period(), evidence, plan.currency(), totals.missingDates(),
            truncated ? totals.truncatedDates() : List.of(), currencies);
    }

    public String text(Answer answer) {
        if (answer.kind() == Kind.UNSUPPORTED) {
            return unsupportedText(answer);
        }
        String dates = dates(answer.period());
        String recorded = answer.evidence() == Evidence.PARTIAL ? " 중 매출 기록이 있는 " + answer.recordedDays() + "일" : "";
        String subject = switch (answer.kind()) {
            case NET_SALES -> "순매출";
            case TOP_PRODUCTS -> "상품별 주문 금액";
            default -> "카테고리별 주문 금액";
        };
        String currency = answer.requestedCurrency() == null ? "" : currencyName(answer.requestedCurrency()) + " ";
        return switch (answer.evidence()) {
            // 기록이 없는 날이 없으면 모두 집계된 기간이다 — 물어본 통화나 상품의 매출만 없다
            case EMPTY -> dates + "의 " + currency + (answer.kind() == Kind.NET_SALES ? "" : "상품 ") + "매출 기록이 없습니다."
                + (answer.missingDates().isEmpty() ? "" : " 매출이 없었거나 아직 집계되지 않았습니다.");
            case TRUNCATED -> dates + "에는 상품이 아주 많아 일부가 집계에서 빠진 날이 있습니다. 순위가 틀릴 수 있어 " + subject + "은 답하지 않았습니다.";
            default -> answer.kind() == Kind.NET_SALES
                ? dates + recorded + "의 순매출은 " + answer.currencies().stream().map(AssistantSalesInquiryAnswerProcessor::netSales).collect(Collectors.joining(", "))
                    + "입니다. " + BASIS_NET
                : dates + recorded + "의 " + subject + "입니다. " + answer.currencies().stream().map(AssistantSalesInquiryAnswerProcessor::first)
                    .collect(Collectors.joining(" ")) + " " + BASIS_GROSS;
        };
    }

    public List<String> notices(Answer answer) {
        if (answer.kind() == Kind.UNSUPPORTED) {
            return List.of();
        }
        List<String> notices = new ArrayList<>();
        if (answer.period().clamped()) {
            notices.add(NOTICE_CLAMPED);
        }
        if (answer.evidence() == Evidence.TRUNCATED) {
            notices.add(NOTICE_TRUNCATED);
        }
        if (answer.evidence() == Evidence.PARTIAL) {
            notices.add(NOTICE_MISSING_DATES);
        }
        if (!answer.currencies().isEmpty() && answer.evidence() != Evidence.TRUNCATED) {
            switch (answer.kind()) {
                case TOP_PRODUCTS -> notices.add(NOTICE_PRODUCT_NAME);
                case CATEGORY_SALES -> notices.add(NOTICE_CATEGORY);
                default -> {
                }
            }
            notices.add(NOTICE_COHORT);
        }
        return List.copyOf(notices);
    }

    private static Plan unsupported(UnsupportedReason reason, AnswerPeriod period) {
        return new Plan(Answer.unsupported(reason, period), null, null, null);
    }

    private static CurrencyAnswer currencyAnswer(Kind kind, CurrencyTotal total, boolean truncated) {
        if (kind == Kind.NET_SALES) {
            return new CurrencyAnswer(total.currency(), total.netAmount(), total.orderCount(), List.of());
        }
        List<Row> rows;
        if (truncated) {
            rows = List.of();
        } else if (kind == Kind.TOP_PRODUCTS) {
            var products = total.topProducts();
            rows = IntStream.range(0, Math.min(products.size(), MAX_PRODUCT_ROWS)).mapToObj(index -> {
                var product = products.get(index);
                return new Row(index + 1, product.name().isEmpty() ? NAMELESS_PRODUCT : product.name(), product.quantity(), product.lineAmount());
            }).toList();
        } else {
            var categories = total.categories();
            rows = IntStream.range(0, Math.min(categories.size(), MAX_CATEGORY_ROWS)).mapToObj(index -> {
                var category = categories.get(index);
                String name = !category.classified() ? UNCLASSIFIED : category.name().isEmpty() ? NAMELESS_CATEGORY : category.name();
                return new Row(index + 1, name, category.quantity(), category.lineAmount());
            }).toList();
        }
        return new CurrencyAnswer(total.currency(), null, null, rows);
    }

    private static String netSales(CurrencyAnswer answer) {
        return money(answer.currency(), answer.netSales()) + "(주문 " + count(answer.orderCount()) + "건)";
    }

    /** 1위 금액이 0 이하이거나 같은 금액이 또 있으면 1위를 말하지 않는다. 표는 그대로 준다. */
    private static String first(CurrencyAnswer answer) {
        String currency = currencyName(answer.currency());
        Row top = answer.rows().getFirst();
        if (top.amount() <= 0) {
            return currency + "는 주문 금액이 있는 항목이 없습니다.";
        }
        if (answer.rows().size() > 1 && answer.rows().get(1).amount() >= top.amount()) {
            return currency + " 1위는 금액이 같은 항목이 있어 하나로 정하지 않았습니다.";
        }
        return currency + " 1위는 ‘" + top.name() + "’(" + count(top.quantity()) + "개, " + money(answer.currency(), top.amount()) + ")입니다.";
    }

    private static String dates(AnswerPeriod period) {
        return period.startDate().equals(period.endDate()) ? period.startDate().toString() : period.startDate() + " ~ " + period.endDate();
    }

    private static String currencyName(CurrencyCode currency) {
        return switch (currency) {
            case KRW -> "원화";
            case USD -> "달러";
        };
    }

    /** 최소 화폐 단위 정수를 자릿수에 맞춰 쓴다. 이진 소수를 거치지 않는다. */
    private static String money(CurrencyCode currency, long amount) {
        int digits = currency.getFractionDigits();
        String unit = switch (currency) {
            case KRW -> "원";
            case USD -> "달러";
        };
        return String.format(Locale.ROOT, "%,." + digits + "f", BigDecimal.valueOf(amount, digits)) + unit;
    }

    private static String count(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    private static String unsupportedText(Answer answer) {
        return switch (answer.unsupportedReason()) {
            case CHANNEL -> "판매 채널이나 유입 경로별 매출은 아직 답할 수 없습니다. 기간별 순매출, 많이 팔린 상품, 카테고리별 매출을 물어봐 주세요.";
            case OTHER_BREAKDOWN -> "그 기준으로 나눈 매출은 아직 답할 수 없습니다. 기간별 순매출, 많이 팔린 상품, 카테고리별 매출을 물어봐 주세요.";
            case SPECIFIC_TARGET -> "특정 상품 · 카테고리 · 주문 · 고객만 고른 매출은 아직 답할 수 없습니다. 기간별 순매출, 많이 팔린 상품, 카테고리별 매출을 물어봐 주세요.";
            case COMPARISON -> "비교 · 증감 · 예측 · 원인은 아직 답할 수 없습니다. 기간을 하나씩 나눠 물어봐 주세요.";
            case NOT_SALES -> "매출 질문에만 답할 수 있습니다. 기간별 순매출, 많이 팔린 상품, 카테고리별 매출을 물어봐 주세요.";
            case UNCLEAR -> "무엇을 묻는지 알 수 없었습니다. ‘지난달 순매출’처럼 기간과 알고 싶은 값을 함께 적어 주세요.";
            case PERIOD_REQUIRED -> "기간을 알 수 없었습니다. ‘지난주’나 ‘12월 1일부터 7일까지’처럼 기간을 함께 적어 주세요.";
            case PERIOD_INVALID -> "시작일이 종료일보다 늦습니다. 기간을 확인해 다시 물어봐 주세요.";
            case PERIOD_NOT_STARTED -> "아직 집계된 날이 없는 기간입니다. 매출은 하루가 끝난 뒤 집계되니 어제까지의 기간으로 물어봐 주세요.";
            case PERIOD_TOO_LONG -> "한 번에 " + MAX_PERIOD_DAYS + "일까지만 답할 수 있습니다. "
                + (answer.period() == null ? "" : dates(answer.period()) + " 기간으로 이해했습니다. ") + "기간을 나눠 물어봐 주세요.";
        };
    }
}
