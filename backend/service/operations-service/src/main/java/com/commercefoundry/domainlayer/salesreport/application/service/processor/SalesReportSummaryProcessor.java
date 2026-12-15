package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.salesreport.application.info.SalesReportInfo;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryFact;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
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
    private static final String PARENT_JOB_ID = "parentJobId";
    private static final String REPORT_ID = "reportId";
    private static final Set<String> RESULT_FIELDS = Set.of("version", PARENT_JOB_ID, REPORT_ID, "lines");
    private static final int MAX_LINE_LENGTH = 160;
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
     * 저장한 통화별 합계만 읽는다. 현재 기간의 결측 여부가 불명확하면 생략한다.
     * 당기와 전기의 주문 집계 기간을 모두 확인할 수 있을 때만 증감을 후보로 삼는다.
     */
    public List<SalesReportSummaryFact> facts(SalesReport report) {
        return readObject(report.resultJson()).map(root -> facts(report.definitionVersion(), report.period(), root)).orElseGet(List::of);
    }

    private List<SalesReportSummaryFact> facts(String version, SalesReportPeriod period, JsonNode root) {
        if (!SalesReport.LEGACY_DEFINITION_VERSION.equals(version) && !SalesReport.DEFINITION_VERSION.equals(version)) {
            return List.of();
        }
        return factsFromStoredTotals(version, period, root);
    }

    /** 읽기에서도 같은 후보만 허용한다. 저장 결과에서 변조됐거나 틀린 문구가 있으면 요약 전체를 버린다. */
    public boolean matchesSnapshot(List<String> lines, SalesReportInfo report) {
        JsonNode snapshot = report.result();
        if (lines.isEmpty() || snapshot == null || !snapshot.isObject()) {
            return false;
        }
        Set<String> candidates = new HashSet<>();
        var period = new SalesReportPeriod(report.periodType(), report.startDate(), report.endDate());
        facts(report.definitionVersion(), period, snapshot).forEach(fact -> candidates.add(fact.text()));
        return lines.stream().allMatch(candidates::remove);
    }

    private List<SalesReportSummaryFact> factsFromStoredTotals(String version, SalesReportPeriod period, JsonNode root) {
        JsonNode missingDates = root.path("missingDates");
        JsonNode currencies = root.path("currencies");
        Long previousMissing = readLong(root.path("previousMissingDateCount"));
        if (!missingDates.isArray() || !missingDates.isEmpty() || !currencies.isArray() || currencies.isEmpty()
            || previousMissing == null || previousMissing < 0) {
            return List.of();
        }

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
            // 통화 합계가 모두 0이면 직전 기간에만 있었던 통화와 구분할 수 없다.
            if (orders == 0 && gross == 0 && refunded == 0 && net == 0) {
                continue;
            }
            facts.add(fact(currency, "ORDER_COUNT", "결제 주문 수는 " + count(orders) + "건입니다."));
            facts.add(fact(currency, "GROSS_AMOUNT", "결제 금액은 " + money(currency, gross) + "입니다."));
            facts.add(fact(currency, "REFUNDED_AMOUNT", "환불 금액은 " + money(currency, refunded) + "입니다."));
            facts.add(fact(currency, "NET_AMOUNT", "순매출은 " + money(currency, net) + "입니다."));
            // 결측일 수는 통화 공통 값이다. 복수 통화면 통화별 직전 날짜가 모두 있는지 알 수 없다.
            if (currencies.size() == 1 && previousMissing == 0 && matchesComparisonPeriods(root, period)
                && hasCurrentOrderCoverage(version, period, section, net)) {
                addComparison(section.path("comparison"), currency, net, facts);
            }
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

    private static boolean hasCurrentOrderCoverage(String version, SalesReportPeriod period, JsonNode section, long net) {
        if (SalesReport.LEGACY_DEFINITION_VERSION.equals(version)) {
            // 하루의 0이 아닌 합계는 그날의 주문 요약을 증명한다. 여러 날이면 결측 목록에 승인 행이 섞일 수 있다.
            JsonNode payments = section.path("paymentMethods");
            return period.startDate().equals(period.endDate()) || payments.isArray() && payments.isEmpty();
        }
        JsonNode daily = section.path("dailyNetSales");
        if (!daily.isArray()) {
            return false;
        }
        var date = period.startDate();
        BigInteger sum = BigInteger.ZERO;
        for (JsonNode point : daily) {
            Long amount = readLong(point.path("netAmount"));
            if (amount == null || date.isAfter(period.endDate()) || !date.toString().equals(point.path("date").stringValue(null))) {
                return false;
            }
            sum = sum.add(BigInteger.valueOf(amount));
            date = date.plusDays(1);
        }
        return date.isAfter(period.endDate()) && sum.equals(BigInteger.valueOf(net));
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
        return new SalesReportSummaryFact(currency + "_" + metric, SalesReportSummaryFact.STORED_TOTALS_PREFIX + currency + " " + text);
    }

    private static String money(String currency, long amount) {
        return switch (currency) {
            case "KRW" -> count(amount) + "원";
            case "USD" -> String.format(Locale.ROOT, "%,.2f달러", BigDecimal.valueOf(amount, 2));
            default -> throw new IllegalArgumentException("지원하지 않는 리포트 통화입니다.");
        };
    }

    private static String count(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    public Optional<String> writeResult(long parentJobId, long reportId, List<SalesReportSummaryFact> facts, List<String> selection) {
        if (!SalesReportSummaryFact.validSelection(selection, facts)) {
            return Optional.empty();
        }
        Map<String, String> textById = new HashMap<>();
        facts.forEach(fact -> textById.put(fact.id(), fact.text()));
        List<String> lines = selection.stream().map(textById::get).toList();
        return Optional.of(mapper.writeValueAsString(Map.of("version", RESULT_VERSION, PARENT_JOB_ID, Long.toString(parentJobId),
            REPORT_ID, Long.toString(reportId), "lines", lines)));
    }

    public List<String> readResult(long parentJobId, long reportId, String resultJson) {
        return readObject(resultJson)
            .filter(root -> root.propertyNames().size() == RESULT_FIELDS.size() && RESULT_FIELDS.containsAll(root.propertyNames()))
            .filter(root -> RESULT_VERSION.equals(root.path("version").asString(""))
                && readId(root.path(PARENT_JOB_ID)).orElse(0) == parentJobId && readId(root.path(REPORT_ID)).orElse(0) == reportId)
            .map(root -> readLines(root.path("lines")))
            .orElseGet(List::of);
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

    private static Long readLong(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToLong() ? node.longValue() : null;
    }
}
