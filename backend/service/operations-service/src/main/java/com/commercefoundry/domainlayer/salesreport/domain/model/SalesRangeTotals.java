package com.commercefoundry.domainlayer.salesreport.domain.model;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * 일별 매출 요약 [startDate, endDate](둘 다 포함, 매장 시간대 날짜)의 합 ({@code sales-report.md} §7). 저장한 리포트가 아니라 읽은 시점의 집계다 —
 * 같은 범위도 다시 집계한 뒤에는 값이 달라질 수 있다. 다른 컨텍스트에 넘기는 값이라 상품 · 카테고리 아이디를 싣지 않는다.
 *
 * @param currencies 기록이 있는 통화별 합. 통화 코드 순이고 환산하지 않는다
 * @param missingDates 일별 요약도 결제수단 행도 없는 날짜 — 매출이 없었거나 아직 집계하지 않은 날이다
 * @param truncatedDates 원천이 상품 행을 상한에서 자른 날짜 — 그날의 상품 · 카테고리 합은 전체가 아니다
 */
public record SalesRangeTotals(LocalDate startDate, LocalDate endDate, List<CurrencyTotal> currencies, List<LocalDate> missingDates,
                               List<LocalDate> truncatedDates) {

    public SalesRangeTotals {
        Objects.requireNonNull(startDate, "startDate");
        Objects.requireNonNull(endDate, "endDate");
        currencies = List.copyOf(currencies);
        missingDates = List.copyOf(missingDates);
        truncatedDates = List.copyOf(truncatedDates);
    }

    /**
     * 금액은 최소 화폐 단위 정수다.
     *
     * @param netAmount 취소 · 환불을 뺀 순매출
     * @param topProducts 주문 줄 금액이 큰 순. 환불을 빼지 않은 값이다
     * @param categories 최상위 카테고리별 주문 줄 금액이 큰 순. 환불을 빼지 않은 값이다
     */
    public record CurrencyTotal(CurrencyCode currency, long netAmount, long orderCount, List<ProductTotal> topProducts, List<CategoryTotal> categories) {

        public CurrencyTotal {
            Objects.requireNonNull(currency, "currency");
            topProducts = List.copyOf(topProducts);
            categories = List.copyOf(categories);
        }
    }

    /** @param name 보이지 않는 문자를 빼고 길이를 줄인 상품명. 남는 글자가 없으면 빈 문자열 */
    public record ProductTotal(String name, long quantity, long lineAmount) {

        public ProductTotal {
            Objects.requireNonNull(name, "name");
        }
    }

    /**
     * @param name 상품명과 같게 정리한 최상위 카테고리 이름. 미분류면 빈 문자열
     * @param classified 카테고리가 없는 상품의 합이면 false
     */
    public record CategoryTotal(String name, boolean classified, long quantity, long lineAmount) {

        public CategoryTotal {
            Objects.requireNonNull(name, "name");
        }
    }
}
