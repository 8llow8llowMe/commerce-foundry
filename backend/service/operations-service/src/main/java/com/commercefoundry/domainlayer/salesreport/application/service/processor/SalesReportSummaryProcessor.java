package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.salesreport.application.info.SalesReportInfo;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportStoredSummary;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryFact;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportZeroSales;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class SalesReportSummaryProcessor {

    public static final String TYPE = "SALES_REPORT_AI_SUMMARY";
    private static final String RESULT_VERSION = "v1";
    /** 기록이 없는 날을 매출 0으로 확인하고 만든 결과. 조회가 작업 이력을 다시 읽지 않도록 확인한 범위를 함께 저장한다. */
    private static final String ZERO_SALES_RESULT_VERSION = "v2";
    private static final String VERSION = "version";
    private static final String PARENT_JOB_ID = "parentJobId";
    private static final String REPORT_ID = "reportId";
    private static final String LINES = "lines";
    private static final String ZERO_SALES_DATES = "zeroSalesDates";
    private static final String PREVIOUS_PERIOD_CONFIRMED = "previousPeriodConfirmed";
    private static final Set<String> RESULT_FIELDS = Set.of(VERSION, PARENT_JOB_ID, REPORT_ID, LINES);
    private static final Set<String> ZERO_SALES_RESULT_FIELDS = Set.of(VERSION, PARENT_JOB_ID, REPORT_ID, LINES, ZERO_SALES_DATES,
        PREVIOUS_PERIOD_CONFIRMED);
    static final int MAX_LINE_LENGTH = 160;
    private static final Set<String> SUPPORTED_CURRENCIES = Set.of("KRW", "USD");
    /** 리포트 증감률 저장 자릿수(SalesReportContent). */
    private static final int RATE_SCALE = 4;

    private final ObjectMapper mapper;
    private final boolean enabled;

    public SalesReportSummaryProcessor(ObjectMapper mapper, @Value("${operations.sales-report.ai-summary-enabled:false}") boolean enabled) {
        this.mapper = mapper;
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }

    public JobRequest jobRequest(long parentJobId) {
        return new JobRequest(TYPE, mapper.writeValueAsString(Map.of(PARENT_JOB_ID, Long.toString(parentJobId))),
            dedupKey(parentJobId), null, 0, null);
    }

    public static String dedupKey(long parentJobId) {
        return "sales-report-ai-summary:" + parentJobId;
    }

    public OptionalLong readParentJobId(String payloadJson) {
        return readObject(payloadJson).filter(root -> root.size() == 1)
            .map(root -> readId(root.path(PARENT_JOB_ID))).orElseGet(OptionalLong::empty);
    }

    /**
     * 저장한 통화별 합계와 1위 상품만 읽는다. 기록이 없는 날이 모두 매출 0으로 확인되지 않으면 생략한다.
     * 당기와 전기의 주문 집계 기간을 모두 확인할 수 있을 때만 증감을 후보로 삼는다.
     */
    public List<SalesReportSummaryFact> facts(SalesReport report, SalesReportZeroSales zeroSales) {
        return readObject(report.resultJson()).map(root -> facts(report.definitionVersion(), report.period(), root, zeroSales)).orElseGet(List::of);
    }

    private static List<SalesReportSummaryFact> facts(String version, SalesReportPeriod period, JsonNode root, SalesReportZeroSales zeroSales) {
        if (!SalesReport.LEGACY_DEFINITION_VERSION.equals(version) && !SalesReport.DEFINITION_VERSION.equals(version)) {
            return List.of();
        }
        return SalesReportMissingDays.read(root, period)
            .filter(missing -> missing.dates().equals(zeroSales.dates()))
            .filter(missing -> !zeroSales.previousPeriodConfirmed() || missing.previousCount() > 0)
            .map(missing -> factsFromStoredTotals(version, period, root, missing, zeroSales))
            .orElseGet(List::of);
    }

    /** 읽기에서도 같은 후보만 허용한다. 저장 결과에서 변조됐거나 틀린 문구가 있으면 요약 전체를 버린다. */
    public boolean matchesSnapshot(SalesReportStoredSummary summary, SalesReportInfo report) {
        JsonNode snapshot = report.result();
        if (summary.lines().isEmpty() || snapshot == null || !snapshot.isObject()) {
            return false;
        }
        Set<String> candidates = new HashSet<>();
        var period = new SalesReportPeriod(report.periodType(), report.startDate(), report.endDate());
        facts(report.definitionVersion(), period, snapshot, summary.zeroSales()).forEach(fact -> candidates.add(fact.text()));
        return summary.lines().stream().allMatch(candidates::remove);
    }

    private static List<SalesReportSummaryFact> factsFromStoredTotals(String version, SalesReportPeriod period, JsonNode root,
                                                                      SalesReportMissingDays missing, SalesReportZeroSales zeroSales) {
        JsonNode currencies = root.path("currencies");
        if (!currencies.isArray() || currencies.isEmpty()) {
            return List.of();
        }
        boolean allDaysZero = zeroSales.dates().size() == period.dates().size();
        boolean previousPeriodComplete = missing.previousCount() == 0 || zeroSales.previousPeriodConfirmed();

        List<SalesReportSummaryFact> facts = new ArrayList<>();
        Set<String> seenCurrencies = new HashSet<>();
        for (JsonNode section : currencies) {
            String currency = section.path("currency").asString("");
            JsonNode totals = section.path("totals");
            Long orders = readLong(totals.path("orderCount"));
            Long gross = readLong(totals.path("grossAmount"));
            Long refunded = readLong(totals.path("refundedAmount"));
            Long net = readLong(totals.path("netAmount"));
            if (!SUPPORTED_CURRENCIES.contains(currency) || !seenCurrencies.add(currency) || orders == null || orders < 0 || gross == null || gross < 0
                || refunded == null || refunded < 0 || net == null || net != gross - refunded) {
                return List.of();
            }
            // 통화 합계가 모두 0이면 직전 기간에만 있었던 통화와 구분할 수 없다. 기간 전체가 매출 0으로 확인됐을 때만 0을 알린다.
            if (!allDaysZero && orders == 0 && gross == 0 && refunded == 0 && net == 0) {
                continue;
            }
            facts.add(fact(currency, "ORDER_COUNT", "결제 주문 수는 " + count(orders) + "건입니다."));
            facts.add(fact(currency, "GROSS_AMOUNT", "결제 금액은 " + money(currency, gross) + "입니다."));
            facts.add(fact(currency, "REFUNDED_AMOUNT", "환불 금액은 " + money(currency, refunded) + "입니다."));
            facts.add(fact(currency, "NET_AMOUNT", "순매출은 " + money(currency, net) + "입니다."));
            // 결측일 수는 통화 공통 값이다. 복수 통화면 통화별 직전 날짜가 모두 있는지 알 수 없다.
            if (currencies.size() == 1 && previousPeriodComplete && matchesComparisonPeriods(root, period)
                && hasCurrentOrderCoverage(version, period, section, net, zeroSales.dates())) {
                addComparison(section.path("comparison"), currency, net, facts);
            }
            SalesReportTopProductFact.from(root.path("truncatedDates"), currency, section.path("topProducts")).ifPresent(facts::add);
        }
        return List.copyOf(facts);
    }

    private static boolean matchesComparisonPeriods(JsonNode root, SalesReportPeriod period) {
        SalesReportPeriod previous = period.previous();
        return period.type().name().equals(root.path("periodType").stringValue(null))
            && period.startDate().toString().equals(root.path("startDate").stringValue(null))
            && period.endDate().toString().equals(root.path("endDate").stringValue(null))
            && previous.startDate().toString().equals(root.path("previousStartDate").stringValue(null))
            && previous.endDate().toString().equals(root.path("previousEndDate").stringValue(null));
    }

    private static boolean hasCurrentOrderCoverage(String version, SalesReportPeriod period, JsonNode section, long net,
                                                   List<LocalDate> zeroSalesDates) {
        if (SalesReport.LEGACY_DEFINITION_VERSION.equals(version)) {
            // 하루의 0이 아닌 합계는 그날의 주문 요약을 증명한다. 여러 날이면 결측 목록에 승인 행이 섞일 수 있다.
            JsonNode payments = section.path("paymentMethods");
            return period.startDate().equals(period.endDate()) || payments.isArray() && payments.isEmpty();
        }
        JsonNode daily = section.path("dailyNetSales");
        if (!daily.isArray()) {
            return false;
        }
        // 일별 순매출에 빠져도 되는 날은 매출 0으로 확인한 날뿐이다. 결제수단 행만 있는 날은 확인 목록에 없어 거절된다.
        var expectedDates = period.dates().stream().filter(date -> !zeroSalesDates.contains(date)).iterator();
        BigInteger sum = BigInteger.ZERO;
        for (JsonNode point : daily) {
            Long amount = readLong(point.path("netAmount"));
            if (amount == null || !expectedDates.hasNext() || !expectedDates.next().toString().equals(point.path("date").stringValue(null))) {
                return false;
            }
            sum = sum.add(BigInteger.valueOf(amount));
        }
        return !expectedDates.hasNext() && sum.equals(BigInteger.valueOf(net));
    }

    private static void addComparison(JsonNode comparison, String currency, long net, List<SalesReportSummaryFact> facts) {
        Long previousOrders = readLong(comparison.path("previousOrderCount"));
        Long previousGross = readLong(comparison.path("previousGrossAmount"));
        Long previousNet = readLong(comparison.path("previousNetAmount"));
        Long difference = readLong(comparison.path("netAmount").path("difference"));
        if (previousOrders == null || previousOrders < 0 || previousGross == null || previousGross < 0 || previousOrders == 0 && previousGross == 0
            || previousNet == null || difference == null) {
            return;
        }
        try {
            if (Math.subtractExact(net, previousNet) == difference) {
                facts.add(fact(currency, "NET_AMOUNT_CHANGE", "직전 기간 대비 순매출 증감액은 " + money(currency, difference) + "입니다."));
                addChangeRate(comparison.path("netAmount").path("rate"), currency, previousNet, difference, facts);
            }
        } catch (ArithmeticException ignored) {
            // 저장된 증감액을 long 범위의 정확한 값으로 확인할 수 없으면 표시하지 않는다.
        }
    }

    /** 저장된 증감률이 검증한 증감액 ÷ 직전 순매출(소수 넷째 자리 HALF_UP)과 같을 때만 백분율 문장을 만든다. */
    private static void addChangeRate(JsonNode storedRate, String currency, long previousNet, long difference, List<SalesReportSummaryFact> facts) {
        if (previousNet <= 0 || !storedRate.isNumber()) {
            return;
        }
        BigDecimal rate = BigDecimal.valueOf(difference).divide(BigDecimal.valueOf(previousNet), RATE_SCALE, RoundingMode.HALF_UP);
        try {
            if (storedRate.decimalValue().compareTo(rate) != 0) {
                return;
            }
        } catch (NumberFormatException ignored) {
            return;
        }
        facts.add(fact(currency, "NET_AMOUNT_CHANGE_RATE", "직전 기간 대비 순매출 증감률은 " + percent(rate) + "입니다."));
    }

    private static String percent(BigDecimal rate) {
        BigDecimal value = rate.movePointRight(2).setScale(RATE_SCALE - 2, RoundingMode.UNNECESSARY);
        return (value.signum() > 0 ? "+" : "") + value.toPlainString() + "%";
    }

    private static SalesReportSummaryFact fact(String currency, String metric, String text) {
        return SalesReportSummaryFact.numbersOnly(currency + "_" + metric, SalesReportSummaryFact.STORED_TOTALS_PREFIX + currency + " " + text);
    }

    static String money(String currency, long amount) {
        return switch (currency) {
            case "KRW" -> count(amount) + "원";
            case "USD" -> String.format(Locale.ROOT, "%,.2f달러", BigDecimal.valueOf(amount, 2));
            default -> throw new IllegalArgumentException("지원하지 않는 리포트 통화입니다.");
        };
    }

    static String count(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    public Optional<String> writeResult(long parentJobId, long reportId, List<SalesReportSummaryFact> facts, List<String> selection,
                                        SalesReportZeroSales zeroSales) {
        Map<String, String> textById = new HashMap<>();
        facts.forEach(fact -> textById.put(fact.id(), fact.text()));
        if (!SalesReportSummaryFact.validSelection(selection, textById.keySet())) {
            return Optional.empty();
        }
        List<String> lines = selection.stream().map(textById::get).toList();
        Map<String, Object> result = new HashMap<>(Map.of(VERSION, RESULT_VERSION, PARENT_JOB_ID, Long.toString(parentJobId),
            REPORT_ID, Long.toString(reportId), LINES, lines));
        if (!SalesReportZeroSales.NONE.equals(zeroSales)) {
            result.put(VERSION, ZERO_SALES_RESULT_VERSION);
            result.put(ZERO_SALES_DATES, zeroSales.dates().stream().map(LocalDate::toString).toList());
            result.put(PREVIOUS_PERIOD_CONFIRMED, zeroSales.previousPeriodConfirmed());
        }
        return Optional.of(mapper.writeValueAsString(result));
    }

    /** 버전별로 정해진 칸과 형식이 정확히 맞는 결과만 읽는다. */
    public Optional<SalesReportStoredSummary> readResult(long parentJobId, long reportId, String resultJson) {
        return readObject(resultJson)
            .filter(root -> readId(root.path(PARENT_JOB_ID)).orElse(0) == parentJobId && readId(root.path(REPORT_ID)).orElse(0) == reportId)
            .flatMap(root -> readZeroSales(root).map(zeroSales -> new SalesReportStoredSummary(readLines(root.path(LINES)), zeroSales)))
            .filter(summary -> !summary.lines().isEmpty());
    }

    private static Optional<SalesReportZeroSales> readZeroSales(JsonNode root) {
        Set<String> fields = Set.copyOf(root.propertyNames());
        String version = root.path(VERSION).stringValue("");
        if (RESULT_VERSION.equals(version) && RESULT_FIELDS.equals(fields)) {
            return Optional.of(SalesReportZeroSales.NONE);
        }
        JsonNode storedDates = root.path(ZERO_SALES_DATES);
        JsonNode previousPeriodConfirmed = root.path(PREVIOUS_PERIOD_CONFIRMED);
        if (!ZERO_SALES_RESULT_VERSION.equals(version) || !ZERO_SALES_RESULT_FIELDS.equals(fields) || !storedDates.isArray()
            || !previousPeriodConfirmed.isBoolean()) {
            return Optional.empty();
        }
        List<LocalDate> dates = new ArrayList<>();
        for (JsonNode storedDate : storedDates) {
            LocalDate date = SalesDailyAggregateResult.parseDate(storedDate.stringValue(null));
            if (date == null) {
                return Optional.empty();
            }
            dates.add(date);
        }
        // 확인한 범위가 없으면 v1로 저장한다. 빈 근거의 v2는 이 서버가 만든 결과가 아니다.
        return Optional.of(new SalesReportZeroSales(dates, previousPeriodConfirmed.booleanValue()))
            .filter(zeroSales -> !SalesReportZeroSales.NONE.equals(zeroSales));
    }

    private static List<String> readLines(JsonNode lines) {
        if (!lines.isArray() || lines.size() < SalesReportSummaryFact.MIN_SELECTED || lines.size() > SalesReportSummaryFact.MAX_SELECTED) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (JsonNode line : lines) {
            String text = line.asString("");
            if (!line.isString() || !text.startsWith(SalesReportSummaryFact.STORED_TOTALS_PREFIX) || text.length() > MAX_LINE_LENGTH
                || text.chars().anyMatch(Character::isISOControl) || result.contains(text)) {
                return List.of();
            }
            result.add(text);
        }
        return List.copyOf(result);
    }

    private Optional<JsonNode> readObject(String json) {
        if (json == null || json.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode root = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(json);
            return Optional.ofNullable(root).filter(JsonNode::isObject);
        } catch (JacksonException ignored) {
            return Optional.empty();
        }
    }

    private static OptionalLong readId(JsonNode node) {
        String value = node.asString("");
        if (!node.isString() || !value.matches("[1-9][0-9]{0,18}")) {
            return OptionalLong.empty();
        }
        try {
            return OptionalLong.of(Long.parseLong(value));
        } catch (NumberFormatException ignored) {
            return OptionalLong.empty();
        }
    }

    static Long readLong(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToLong() ? node.longValue() : null;
    }
}
