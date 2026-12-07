package com.commercefoundry.domainlayer.salesreport.application.model;

import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesDailyRowsQueryResult;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 매출 리포트 내용 — {@code sales_report.result_json} 에 이 모양 그대로 저장하고 어드민 상세가 그대로 돌려준다 ({@code sales-report.md} §7).
 * 일별 요약 세 테이블만 합산한다(원천 재호출 없음). 통화는 섞지 않는다 — 통화마다 따로 합하고 환산하지 않는다. 날짜 · 상품 · 카테고리 · 결제수단 단위로 합하며
 * 주문번호 · 회원 · 고객 정보는 없다. 아이디는 문자열, 날짜는 {@code yyyy-MM-dd} 문자열이다.
 *
 * <p>계산 규칙 (정의 {@code v1} · {@code v2})
 * <ul>
 *   <li>객단가 = 결제 금액 합 ÷ 주문 수, 최소 화폐 단위 정수로 반올림(0.5 는 올림, HALF_UP). 주문이 없으면 null.</li>
 *   <li>취소율 · 반품률 = 취소 · 반품 클레임이 있는 주문 수 ÷ 주문 수 (결제일 코호트), 소수 넷째 자리 반올림(0.1234 = 12.34%). 주문이 없으면 null.</li>
 *   <li>증감 = 이번 값 - 직전 같은 단위 기간 값, 증감률 = 증감 ÷ 직전 값(소수 넷째 자리 반올림). 직전 값이 0 이면 증감률은 null.</li>
 *   <li>상위 상품은 통화별 줄 금액 합 순 {@value #TOP_PRODUCT_LIMIT}개(같으면 수량 많은 순 · 상품 아이디 작은 순). 카테고리는 최상위 카테고리별 합이고 미분류를 한 줄로 둔다.</li>
 *   <li>결제수단은 PG 최초 승인 원금 합이라 순매출이 아니다.</li>
 *   <li>v2의 일별 순매출은 이번 기간 일별 요약의 날짜별 순매출 합이다. 같은 통화에서 배송 범위를 합치고 요약이 있는 날짜만 저장한다.</li>
 * </ul>
 *
 * @param missingDates 기간 안에서 일별 요약도 결제수단 행도 없는 날짜 — 아직 집계하지 않았거나 매출이 없던 날이다
 * @param truncatedDates 원천이 상품 행을 상한에서 자른 날짜 — 그날의 상품 · 카테고리 합은 전체가 아니다
 * @param previousMissingDateCount 직전 기간에서 일별 요약이 없는 날짜 수 — 0 이 아니면 증감을 조심해서 읽는다
 * @param sourceDefinitionVersions 합산한 일별 요약 행의 원천 정의 버전
 * @param notices 운영자가 읽는 안내 문구
 */
public record SalesReportContent(String periodType, String startDate, String endDate, String previousStartDate, String previousEndDate, String zone,
                                 List<CurrencySection> currencies, List<String> missingDates, List<String> truncatedDates, int previousMissingDateCount,
                                 List<String> sourceDefinitionVersions, List<String> notices) {

    public static final int TOP_PRODUCT_LIMIT = 10;
    static final int RATE_SCALE = 4;

    public static final String NOTICE_COHORT = "결제한 날 기준으로 세며 이후 취소 · 반품으로 수치가 바뀔 수 있습니다.";
    public static final String NOTICE_LATE_CLAIMS = "30일이 지난 뒤의 취소 · 반품은 반영되지 않습니다.";
    public static final String NOTICE_PRODUCT_NAME = "상품명은 집계할 때의 이름입니다.";
    public static final String NOTICE_CATEGORY = "카테고리는 지금 기준입니다.";
    public static final String NOTICE_PAYMENT_METHOD = "결제수단별 금액은 처음 승인된 금액이라 취소 · 환불을 빼지 않았습니다. 순매출과 다릅니다.";
    public static final String NOTICE_MISSING_DATES = "매출 기록이 없는 날짜가 있습니다. 매출이 없었거나 아직 집계되지 않은 날입니다.";
    public static final String NOTICE_TRUNCATED_DATES = "상품이 아주 많은 날이 있어 그날의 상품 · 카테고리 합계가 전체가 아닙니다.";

    public SalesReportContent {
        currencies = List.copyOf(currencies);
        missingDates = List.copyOf(missingDates);
        truncatedDates = List.copyOf(truncatedDates);
        sourceDefinitionVersions = List.copyOf(sourceDefinitionVersions);
        notices = List.copyOf(notices);
    }

    /** 한 통화의 합계 · 일별 순매출 · 비교 · 상위 상품 · 카테고리 · 결제수단. */
    public record CurrencySection(String currency, Totals totals, List<ShippingScopeTotal> shippingScopes, Comparison comparison,
                                  List<TopProduct> topProducts, List<CategoryTotal> categories, List<PaymentMethodTotal> paymentMethods,
                                  @JsonInclude(JsonInclude.Include.NON_NULL) List<DailyNetSale> dailyNetSales) {
    }

    /** 현재 기간에 기록된 날짜의 순매출. 날짜는 매장 시간대, 금액은 상위 통화의 최소 단위다. */
    public record DailyNetSale(String date, long netAmount) {
    }

    /** 기존 기간 집계의 산술 오류와 구분해 일별 순매출 계산 실패만 작업 오류로 번역한다. */
    public static final class DailyNetSalesOverflowException extends RuntimeException {

        private DailyNetSalesOverflowException(ArithmeticException cause) {
            super(cause);
        }
    }

    /** 결제수단별 승인 건수 또는 최초 승인 원금의 기간 합계가 long 범위를 넘었다. */
    public static final class PaymentMethodTotalOverflowException extends RuntimeException {

        private PaymentMethodTotalOverflowException(ArithmeticException cause) {
            super(cause);
        }
    }

    /**
     * @param averageOrderAmount 객단가 (최소 화폐 단위 정수). 주문이 없으면 null
     * @param cancellationRate 취소율 (0 ~ 1, 소수 넷째 자리). 주문이 없으면 null
     * @param returnRate 반품률 (0 ~ 1, 소수 넷째 자리). 주문이 없으면 null
     */
    public record Totals(long orderCount, long grossAmount, long refundedAmount, long netAmount, Long averageOrderAmount, long cancellationOrderCount,
                         long returnOrderCount, BigDecimal cancellationRate, BigDecimal returnRate) {
    }

    /** 배송 범위(DOMESTIC 국내 / INTERNATIONAL 해외)별 합. */
    public record ShippingScopeTotal(String shippingScope, long orderCount, long grossAmount, long refundedAmount, long netAmount) {
    }

    /** 직전 같은 단위 기간과의 비교. */
    public record Comparison(long previousOrderCount, long previousGrossAmount, long previousNetAmount, Change orderCount, Change grossAmount,
                             Change netAmount) {
    }

    /** @param rate 증감률 (소수 넷째 자리). 직전 값이 0 이면 null */
    public record Change(long difference, BigDecimal rate) {
    }

    public record TopProduct(int rank, String productId, String productName, long quantity, long lineAmount, long orderCount) {
    }

    /** @param rootCategoryId 최상위 카테고리 아이디. 미분류면 null */
    public record CategoryTotal(String rootCategoryId, String rootCategoryName, boolean classified, long quantity, long lineAmount) {
    }

    public record PaymentMethodTotal(String method, long approvalCount, long grossApprovedAmount) {
    }

    /**
     * 이번 기간 행 · 직전 기간 요약 행으로 내용을 만든다.
     *
     * @param current 이번 기간 [startDate, endDate] 의 일별 요약 · 상품 합 · 결제수단 · 잘린 날짜
     * @param previousSummaries 직전 기간의 일별 요약 행
     * @param dailyTrendEnabled v2에서 현재 기간의 일별 순매출을 계산한다. v1에서는 계산과 저장을 생략한다
     */
    public static SalesReportContent assemble(SalesReportPeriod period, ZoneId zone, SalesDailyRowsQueryResult current,
                                              List<SalesDailyRowsQueryResult.Summary> previousSummaries, boolean dailyTrendEnabled) {
        Objects.requireNonNull(period, "period");
        Objects.requireNonNull(zone, "zone");
        SalesReportPeriod previousPeriod = period.previous();

        Set<String> currencyCodes = new TreeSet<>();
        current.summaries().forEach(row -> currencyCodes.add(row.currency()));
        current.productTotals().forEach(row -> currencyCodes.add(row.currency()));
        current.paymentMethods().forEach(row -> currencyCodes.add(row.currency()));
        previousSummaries.forEach(row -> currencyCodes.add(row.currency()));

        List<CurrencySection> sections = new ArrayList<>();
        for (String code : currencyCodes) {
            sections.add(section(code, current, previousSummaries, dailyTrendEnabled));
        }

        Set<LocalDate> recordedDates = new HashSet<>();
        current.summaries().forEach(row -> recordedDates.add(row.salesDate()));
        current.paymentMethods().forEach(row -> recordedDates.add(row.salesDate()));
        List<String> missing = period.dates().stream().filter(day -> !recordedDates.contains(day)).map(LocalDate::toString).toList();

        Set<LocalDate> previousRecorded = new HashSet<>();
        previousSummaries.forEach(row -> previousRecorded.add(row.salesDate()));
        int previousMissing = (int) previousPeriod.dates().stream().filter(day -> !previousRecorded.contains(day)).count();

        List<String> truncated = current.truncatedDates().stream().sorted().map(LocalDate::toString).toList();
        List<String> versions = current.summaries().stream().map(SalesDailyRowsQueryResult.Summary::definitionVersion).distinct().sorted().toList();

        List<String> noticeLines = new ArrayList<>(List.of(NOTICE_COHORT, NOTICE_LATE_CLAIMS, NOTICE_PRODUCT_NAME, NOTICE_CATEGORY, NOTICE_PAYMENT_METHOD));
        if (!missing.isEmpty()) {
            noticeLines.add(NOTICE_MISSING_DATES);
        }
        if (!truncated.isEmpty()) {
            noticeLines.add(NOTICE_TRUNCATED_DATES);
        }

        return new SalesReportContent(period.type().name(), period.startDate().toString(), period.endDate().toString(),
            previousPeriod.startDate().toString(), previousPeriod.endDate().toString(), zone.getId(), sections, missing, truncated, previousMissing,
            versions, noticeLines);
    }

    private static CurrencySection section(String currency, SalesDailyRowsQueryResult current, List<SalesDailyRowsQueryResult.Summary> previousSummaries,
                                           boolean dailyTrendEnabled) {
        List<SalesDailyRowsQueryResult.Summary> mine = current.summaries().stream().filter(row -> row.currency().equals(currency)).toList();
        List<SalesDailyRowsQueryResult.Summary> before = previousSummaries.stream().filter(row -> row.currency().equals(currency)).toList();

        long orderCount = mine.stream().mapToLong(SalesDailyRowsQueryResult.Summary::paidOrderCount).sum();
        long grossAmount = mine.stream().mapToLong(SalesDailyRowsQueryResult.Summary::grossAmount).sum();
        long refundedAmount = mine.stream().mapToLong(SalesDailyRowsQueryResult.Summary::refundedAmount).sum();
        long netAmount = mine.stream().mapToLong(SalesDailyRowsQueryResult.Summary::netAmount).sum();
        long cancellations = mine.stream().mapToLong(SalesDailyRowsQueryResult.Summary::cancellationOrderCount).sum();
        long returns = mine.stream().mapToLong(SalesDailyRowsQueryResult.Summary::returnOrderCount).sum();
        Totals totals = new Totals(orderCount, grossAmount, refundedAmount, netAmount, averageOrderAmount(grossAmount, orderCount), cancellations, returns,
            ratio(cancellations, orderCount), ratio(returns, orderCount));

        long previousOrderCount = before.stream().mapToLong(SalesDailyRowsQueryResult.Summary::paidOrderCount).sum();
        long previousGrossAmount = before.stream().mapToLong(SalesDailyRowsQueryResult.Summary::grossAmount).sum();
        long previousNetAmount = before.stream().mapToLong(SalesDailyRowsQueryResult.Summary::netAmount).sum();
        Comparison comparison = new Comparison(previousOrderCount, previousGrossAmount, previousNetAmount, change(orderCount, previousOrderCount),
            change(grossAmount, previousGrossAmount), change(netAmount, previousNetAmount));

        List<MergedProduct> merged = mergeProducts(current.productTotals().stream().filter(row -> row.currency().equals(currency)).toList());
        return new CurrencySection(currency, totals, shippingScopes(mine), comparison, topProducts(merged), categories(merged),
            paymentMethods(current.paymentMethods().stream().filter(row -> row.currency().equals(currency)).toList()),
            dailyTrendEnabled ? dailyNetSales(mine) : null);
    }

    private static List<DailyNetSale> dailyNetSales(List<SalesDailyRowsQueryResult.Summary> rows) {
        Map<LocalDate, Long> sums = new TreeMap<>();
        for (SalesDailyRowsQueryResult.Summary row : rows) {
            try {
                sums.merge(row.salesDate(), row.netAmount(), Math::addExact);
            } catch (ArithmeticException exception) {
                throw new DailyNetSalesOverflowException(exception);
            }
        }
        return sums.entrySet().stream().map(entry -> new DailyNetSale(entry.getKey().toString(), entry.getValue())).toList();
    }

    private static List<ShippingScopeTotal> shippingScopes(List<SalesDailyRowsQueryResult.Summary> rows) {
        Map<String, long[]> sums = new LinkedHashMap<>();
        rows.stream().sorted(Comparator.comparing(SalesDailyRowsQueryResult.Summary::shippingScope)).forEach(row -> {
            long[] sum = sums.computeIfAbsent(row.shippingScope(), key -> new long[4]);
            sum[0] += row.paidOrderCount();
            sum[1] += row.grossAmount();
            sum[2] += row.refundedAmount();
            sum[3] += row.netAmount();
        });
        List<ShippingScopeTotal> scopes = new ArrayList<>();
        sums.forEach((scope, sum) -> scopes.add(new ShippingScopeTotal(scope, sum[0], sum[1], sum[2], sum[3])));
        return scopes;
    }

    /** 상품 하나의 기간 합 — 이름 · 카테고리는 가장 늦은 날짜 줄의 값이다. */
    private record MergedProduct(long productId, String productName, Long rootCategoryId, String rootCategoryName, long quantity, long lineAmount,
                                 long orderCount, LocalDate lastSalesDate) {

        MergedProduct plus(SalesDailyRowsQueryResult.ProductTotal row) {
            boolean newer = row.lastSalesDate().isAfter(lastSalesDate);
            return new MergedProduct(productId, newer ? row.productName() : productName, newer ? row.rootCategoryId() : rootCategoryId,
                newer ? row.rootCategoryName() : rootCategoryName, quantity + row.quantity(), lineAmount + row.lineAmount(), orderCount + row.orderCount(),
                newer ? row.lastSalesDate() : lastSalesDate);
        }
    }

    private static List<MergedProduct> mergeProducts(List<SalesDailyRowsQueryResult.ProductTotal> rows) {
        Map<Long, MergedProduct> byProduct = new LinkedHashMap<>();
        for (SalesDailyRowsQueryResult.ProductTotal row : rows) {
            MergedProduct existing = byProduct.get(row.productId());
            byProduct.put(row.productId(), existing == null
                ? new MergedProduct(row.productId(), row.productName(), row.rootCategoryId(), row.rootCategoryName(), row.quantity(), row.lineAmount(),
                    row.orderCount(), row.lastSalesDate())
                : existing.plus(row));
        }
        return List.copyOf(byProduct.values());
    }

    private static List<TopProduct> topProducts(List<MergedProduct> merged) {
        List<MergedProduct> ranked = merged.stream()
            .sorted(Comparator.comparingLong(MergedProduct::lineAmount).reversed()
                .thenComparing(Comparator.comparingLong(MergedProduct::quantity).reversed())
                .thenComparingLong(MergedProduct::productId))
            .limit(TOP_PRODUCT_LIMIT)
            .toList();
        List<TopProduct> top = new ArrayList<>();
        for (int index = 0; index < ranked.size(); index++) {
            MergedProduct item = ranked.get(index);
            top.add(new TopProduct(index + 1, Long.toString(item.productId()), item.productName(), item.quantity(), item.lineAmount(), item.orderCount()));
        }
        return top;
    }

    /** 최상위 카테고리별 합 — 미분류는 한 줄. 이름은 그 카테고리에서 가장 늦은 날짜 상품의 값이다. 줄 금액 합 순, 같으면 분류된 쪽 · 아이디 작은 순. */
    private static List<CategoryTotal> categories(List<MergedProduct> merged) {
        Map<Long, MergedProduct> byCategory = new LinkedHashMap<>();
        MergedProduct unclassified = null;
        for (MergedProduct item : merged) {
            if (item.rootCategoryId() == null) {
                unclassified = unclassified == null ? item : sumInto(unclassified, item);
            } else {
                MergedProduct existing = byCategory.get(item.rootCategoryId());
                byCategory.put(item.rootCategoryId(), existing == null ? item : sumInto(existing, item));
            }
        }
        List<CategoryTotal> rows = new ArrayList<>();
        byCategory.values().forEach(sum -> rows.add(new CategoryTotal(Long.toString(sum.rootCategoryId()), sum.rootCategoryName(), true, sum.quantity(),
            sum.lineAmount())));
        if (unclassified != null) {
            rows.add(new CategoryTotal(null, null, false, unclassified.quantity(), unclassified.lineAmount()));
        }
        rows.sort(SalesReportContent::compareCategories);
        return rows;
    }

    private static int compareCategories(CategoryTotal left, CategoryTotal right) {
        int byAmount = Long.compare(right.lineAmount(), left.lineAmount());
        if (byAmount != 0) {
            return byAmount;
        }
        if (left.classified() != right.classified()) {
            return left.classified() ? -1 : 1;
        }
        return left.classified() ? Long.compare(Long.parseLong(left.rootCategoryId()), Long.parseLong(right.rootCategoryId())) : 0;
    }

    /** 카테고리 합에 상품 하나를 더한다 — 이름은 더 늦은 날짜 쪽이다. 상품 칸은 쓰지 않는다. */
    private static MergedProduct sumInto(MergedProduct total, MergedProduct item) {
        boolean newer = item.lastSalesDate().isAfter(total.lastSalesDate());
        return new MergedProduct(total.productId(), total.productName(), total.rootCategoryId(), newer ? item.rootCategoryName() : total.rootCategoryName(),
            total.quantity() + item.quantity(), total.lineAmount() + item.lineAmount(), 0, newer ? item.lastSalesDate() : total.lastSalesDate());
    }

    private static List<PaymentMethodTotal> paymentMethods(List<SalesDailyRowsQueryResult.PaymentMethod> rows) {
        Map<String, long[]> sums = new LinkedHashMap<>();
        for (SalesDailyRowsQueryResult.PaymentMethod row : rows) {
            long[] sum = sums.computeIfAbsent(row.method(), key -> new long[2]);
            try {
                sum[0] = Math.addExact(sum[0], row.approvalCount());
                sum[1] = Math.addExact(sum[1], row.grossApprovedAmount());
            } catch (ArithmeticException exception) {
                throw new PaymentMethodTotalOverflowException(exception);
            }
        }
        List<PaymentMethodTotal> methods = new ArrayList<>();
        sums.forEach((method, sum) -> methods.add(new PaymentMethodTotal(method, sum[0], sum[1])));
        methods.sort(Comparator.comparingLong(PaymentMethodTotal::grossApprovedAmount).reversed().thenComparing(PaymentMethodTotal::method));
        return methods;
    }

    /** 객단가 — 최소 화폐 단위 정수, HALF_UP. 주문이 없으면 null. */
    static Long averageOrderAmount(long grossAmount, long orderCount) {
        if (orderCount == 0) {
            return null;
        }
        return BigDecimal.valueOf(grossAmount).divide(BigDecimal.valueOf(orderCount), 0, RoundingMode.HALF_UP).longValueExact();
    }

    static BigDecimal ratio(long numerator, long denominator) {
        if (denominator == 0) {
            return null;
        }
        return BigDecimal.valueOf(numerator).divide(BigDecimal.valueOf(denominator), RATE_SCALE, RoundingMode.HALF_UP);
    }

    static Change change(long value, long previousValue) {
        return new Change(value - previousValue, ratio(value - previousValue, previousValue));
    }
}
