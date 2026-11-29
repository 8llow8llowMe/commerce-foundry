package com.commercefoundry.domainlayer.salesreport.domain.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 매장 시간대 하루의 매출 요약 한 벌 ({@code sales-report.md}). 저장은 날짜 단위 통째 교체다 — 이 객체가 그 날짜의 세 테이블 행 전부다.
 * 금액은 최소 화폐 단위 정수이고 통화마다 따로 있다(환산 · 합산 없음). 주문 · 회원 식별자와 고객 정보는 없다.
 *
 * @param salesDate 매장 시간대 날짜
 * @param definitionVersion 원천 주문 집계의 정의 버전 — 요약 · 상품 행에 함께 남는다
 * @param productsTruncated 원천이 그날 상품 행을 상한에서 잘랐는가 — 상품 행에 함께 남는다
 * @param aggregatedAt 집계 시각 — 세 테이블 행에 함께 남는다
 */
public record SalesDailyReport(LocalDate salesDate, String definitionVersion, boolean productsTruncated, Instant aggregatedAt,
                               List<Summary> summaries, List<Product> products, List<PaymentMethod> paymentMethods) {

    public SalesDailyReport {
        Objects.requireNonNull(salesDate, "salesDate");
        Objects.requireNonNull(aggregatedAt, "aggregatedAt");
        if (definitionVersion == null || definitionVersion.isBlank()) {
            throw new IllegalArgumentException("definitionVersion 이 없습니다.");
        }
        summaries = List.copyOf(summaries);
        products = List.copyOf(products);
        paymentMethods = List.copyOf(paymentMethods);
        requireDistinct(summaries.stream().map(row -> row.currency() + "|" + row.shippingScope()).toList(), "summary");
        requireDistinct(products.stream().map(row -> row.productId() + "|" + row.currency()).toList(), "product");
        requireDistinct(paymentMethods.stream().map(row -> row.currency() + "|" + row.method()).toList(), "payment method");
    }

    /** 일별 행 수 합 — 결과 요약 · 로그용. */
    public int rowCount() {
        return summaries.size() + products.size() + paymentMethods.size();
    }

    /** (통화, 배송 범위)별 결제 승인 코호트 매출. */
    public record Summary(String currency, String shippingScope, long paidOrderCount, long itemsAmount, long shippingFeeAmount, long grossAmount,
                          long refundedAmount, long netAmount, long cancellationOrderCount, long returnOrderCount) {

        public Summary {
            requireCode(currency, shippingScope);
            requireNonNegative(paidOrderCount, itemsAmount, shippingFeeAmount, grossAmount, refundedAmount, netAmount, cancellationOrderCount, returnOrderCount);
        }
    }

    /**
     * (상품, 통화)별 주문 항목 합. 상품명은 집계 당시 주문 스냅숏 이름, 카테고리는 집계 시점의 현재 대표 카테고리다.
     * 카테고리 네 칸은 모두 있거나(분류) 모두 null(미분류)이다.
     */
    public record Product(long productId, String currency, String productName, long quantity, long lineAmount, long orderCount,
                          Long categoryId, String categoryName, Long rootCategoryId, String rootCategoryName) {

        public Product {
            if (productId < 1) {
                throw new IllegalArgumentException("productId 는 양수여야 합니다.");
            }
            requireCode(currency, currency);
            Objects.requireNonNull(productName, "productName");
            requireNonNegative(quantity, lineAmount, orderCount);
            boolean classified = categoryId != null;
            if (classified != (categoryName != null) || classified != (rootCategoryId != null) || classified != (rootCategoryName != null)) {
                throw new IllegalArgumentException("카테고리 칸은 모두 있거나 모두 비어야 합니다.");
            }
        }

        public boolean classified() {
            return categoryId != null;
        }
    }

    /** (통화, 결제수단 코드)별 정상 승인 건수 · 최초 승인 원금 합. 순매출이 아니다. */
    public record PaymentMethod(String currency, String method, long approvalCount, long grossApprovedAmount) {

        public PaymentMethod {
            requireCode(currency, method);
            requireNonNegative(approvalCount, grossApprovedAmount);
        }
    }

    private static void requireCode(String currency, String code) {
        if (currency == null || currency.isBlank() || code == null || code.isBlank()) {
            throw new IllegalArgumentException("통화 · 코드가 없습니다.");
        }
    }

    private static void requireNonNegative(long... values) {
        for (long value : values) {
            if (value < 0) {
                throw new IllegalArgumentException("건수 · 금액은 음수일 수 없습니다.");
            }
        }
    }

    private static void requireDistinct(List<String> keys, String kind) {
        Set<String> seen = new HashSet<>();
        for (String key : keys) {
            if (!seen.add(key)) {
                throw new IllegalArgumentException("같은 키의 " + kind + " 행이 둘 이상입니다.");
            }
        }
    }
}
