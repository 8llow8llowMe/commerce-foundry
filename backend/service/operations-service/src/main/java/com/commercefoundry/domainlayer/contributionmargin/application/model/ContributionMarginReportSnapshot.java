package com.commercefoundry.domainlayer.contributionmargin.application.model;

import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.Status;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.Totals;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** 기존 Job의 성공 결과에 저장하는 공헌이익 상세용 스냅숏 v1. */
public record ContributionMarginReportSnapshot(int version, long reportId, Query query, List<CurrencyRow> currencies) {

    public static final int VERSION = 1;
    public static final int RANKING_LIMIT = 20;
    public static final int MAX_JSON_BYTES = 64 * 1024;

    private static final Comparator<ProductRow> BY_SALES = Comparator.comparingLong((ProductRow row) -> row.totals().merchandiseNetSales())
        .reversed().thenComparingLong(ProductRow::productId);
    private static final Comparator<ProductRow> BY_MARGIN = Comparator.comparingLong((ProductRow row) -> row.totals().contributionMargin())
        .reversed().thenComparingLong(ProductRow::productId);

    public ContributionMarginReportSnapshot {
        Objects.requireNonNull(query);
        currencies = List.copyOf(currencies);
        var seen = EnumSet.noneOf(CurrencyCode.class);
        if (version != VERSION || reportId <= 0 || currencies.stream().anyMatch(row -> !seen.add(row.currency()) || !includes(query, row.currency()))) {
            throw new IllegalArgumentException("공헌이익 상세 버전 또는 통화가 올바르지 않습니다.");
        }
    }

    /** 코호트가 검증된 전체 계산 결과에서 두 순위의 상위 행을 뽑고 합집합만 저장한다. */
    public static ContributionMarginReportSnapshot capture(long reportId, Query query, ContributionMarginResult result) {
        var productsByCurrency = new EnumMap<CurrencyCode, List<ProductRow>>(CurrencyCode.class);
        result.products().forEach((key, totals) -> {
            if (!result.currencies().containsKey(key.currency())) {
                throw new IllegalArgumentException("상품 통화의 전체 집계가 없습니다.");
            }
            productsByCurrency.computeIfAbsent(key.currency(), unused -> new ArrayList<>()).add(new ProductRow(key.productId(), totals));
        });
        List<CurrencyRow> currencies = result.currencies().entrySet().stream().sorted(Map.Entry.comparingByKey()).map(entry -> {
            List<ProductRow> products = productsByCurrency.getOrDefault(entry.getKey(), List.of());
            var selected = new TreeMap<Long, ProductRow>();
            salesRanking(products).forEach(row -> selected.put(row.productId(), row));
            marginRanking(products).forEach(row -> selected.put(row.productId(), row));
            return new CurrencyRow(entry.getKey(), entry.getValue(), List.copyOf(selected.values()));
        }).toList();
        return new ContributionMarginReportSnapshot(VERSION, reportId, query, currencies);
    }

    public static List<ProductRow> salesRanking(List<ProductRow> products) {
        return products.stream().sorted(BY_SALES).limit(RANKING_LIMIT).toList();
    }

    public static List<ProductRow> marginRanking(List<ProductRow> products) {
        return products.stream().filter(row -> row.totals().status() == Status.COMPLETE).sorted(BY_MARGIN).limit(RANKING_LIMIT).toList();
    }

    private static boolean includes(Query query, CurrencyCode currency) {
        return query.currency() == null || query.currency() == currency;
    }

    private static void validateAmounts(Totals totals) {
        if (totals.merchandiseNetSales() < 0 || totals.goodsCost() < 0 || totals.packagingCost() < 0
            || totals.netShippingRevenue() < 0 || totals.returnDeductionRevenue() < 0) {
            throw new IllegalArgumentException("공헌이익 상세의 금액이 올바르지 않습니다.");
        }
        totals.contributionMargin();
    }

    public record CurrencyRow(CurrencyCode currency, Totals totals, List<ProductRow> products) {

        public CurrencyRow {
            Objects.requireNonNull(currency);
            products = List.copyOf(products);
            validateAmounts(totals);
            if (products.size() > RANKING_LIMIT * 2 || products.stream().map(ProductRow::productId).distinct().count() != products.size()) {
                throw new IllegalArgumentException("공헌이익 상세의 상품 범위가 올바르지 않습니다.");
            }
            verifyRankingSubtotals(totals, products);
        }

        private static void verifyRankingSubtotals(Totals total, List<ProductRow> products) {
            long remainingSales = total.merchandiseNetSales();
            long remainingGoods = total.goodsCost();
            long remainingPackaging = total.packagingCost();
            for (ProductRow product : products) {
                Totals row = product.totals();
                if (row.merchandiseNetSales() > remainingSales || row.goodsCost() > remainingGoods || row.packagingCost() > remainingPackaging) {
                    throw new IllegalArgumentException("순위 상품의 소계가 통화 합계를 초과합니다.");
                }
                remainingSales -= row.merchandiseNetSales();
                remainingGoods -= row.goodsCost();
                remainingPackaging -= row.packagingCost();
            }
        }
    }

    public record ProductRow(long productId, Totals totals) {

        public ProductRow {
            validateAmounts(totals);
            if (productId <= 0 || totals.netShippingRevenue() != 0 || totals.returnDeductionRevenue() != 0 || totals.unallocatedFee() != 0) {
                throw new IllegalArgumentException("공헌이익 상세의 상품 근거가 올바르지 않습니다.");
            }
        }
    }
}
