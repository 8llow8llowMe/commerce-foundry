package com.commercefoundry.domainlayer.salesreport.application.port.out.query;

import java.time.LocalDate;
import java.util.List;

/**
 * 리포트 기간의 일별 요약 읽기 결과 — 매출 리포트 작업이 원천을 다시 부르지 않고 이것만 합산한다 ({@code sales-report.md} §7).
 * 상품은 기간 안에서 (통화, 상품, 상품명, 최상위 카테고리)별로 이미 합한 값이다 — 날짜별 상품 행(하루 통화별 최대 1000행)을 메모리에 다 올리지 않는다.
 *
 * @param truncatedDates 원천이 상품 행을 상한에서 자른 날짜 — 그날 상품 · 카테고리 합은 전체가 아니다
 */
public record SalesDailyRowsQueryResult(List<Summary> summaries, List<ProductTotal> productTotals, List<PaymentMethod> paymentMethods,
                                        List<LocalDate> truncatedDates) {

    public SalesDailyRowsQueryResult {
        summaries = List.copyOf(summaries);
        productTotals = List.copyOf(productTotals);
        paymentMethods = List.copyOf(paymentMethods);
        truncatedDates = List.copyOf(truncatedDates);
    }

    /** 일별 (통화, 배송 범위) 요약 한 행. */
    public record Summary(LocalDate salesDate, String currency, String shippingScope, long paidOrderCount, long grossAmount, long refundedAmount,
                          long netAmount, long cancellationOrderCount, long returnOrderCount, String definitionVersion) {
    }

    /**
     * 기간 안 (통화, 상품, 상품명, 최상위 카테고리)별 합. 같은 상품이 기간 중 이름 · 카테고리가 바뀌었으면 여러 줄이다 — {@code lastSalesDate} 가 가장 늦은 줄의 이름 · 카테고리를 쓴다.
     * 최상위 카테고리 두 칸이 null 이면 미분류다.
     */
    public record ProductTotal(String currency, long productId, String productName, Long rootCategoryId, String rootCategoryName, long quantity,
                               long lineAmount, long orderCount, LocalDate lastSalesDate) {
    }

    /** 일별 (통화, 결제수단) 정상 승인 한 행 — 최초 승인 원금이라 순매출이 아니다. */
    public record PaymentMethod(LocalDate salesDate, String currency, String method, long approvalCount, long grossApprovedAmount) {
    }
}
