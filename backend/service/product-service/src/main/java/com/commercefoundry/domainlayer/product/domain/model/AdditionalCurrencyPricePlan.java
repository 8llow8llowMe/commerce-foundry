package com.commercefoundry.domainlayer.product.domain.model;

import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.LongSupplier;

/**
 * 추가 통화(기준통화 밖) 가격행의 병합 편집 계획 (#20 B2). 순수 계획이며 부모 상품 CAS 를 잡은 같은 트랜잭션에서 준비 · 소비한다.
 *
 * <p>병합 규칙 ({@code usd-pricing-guide.md} §7-2) — 요청에 없는 통화 · SKU 는 보존한다. 통화 삭제는 그 통화의 상품 가격행과 SKU 행 전부를 지운다.
 * 통화 저장은 판매가 · 정가 한 쌍을 교체하고, SKU 추가금은 값이면 upsert(0 은 실제 0), 삭제 목록이면 그 SKU 행만 지운다.
 * 기준통화 행은 만들거나 바꾸거나 지우지 않는다 — 기준통화는 legacy writer 가 legacy 값과 함께 쓴다.
 *
 * <p>판정 순서는 기준통화 편집({@link Reason#BASE_CURRENCY}) → 소속 밖 SKU({@link Reason#FOREIGN_SKU}) → 편집한 통화의 지원 SKU 0개
 * ({@link Reason#NO_SUPPORTED_SKU}) → 행 · 최종 {@link PriceBook} 의 가격 규칙({@link Reason#PRICE_RULE}) 이다.
 * {@link PriceBook} 자체는 지원 SKU 0개를 허용하므로 0개 거절은 이 계획만 한다 — 기존 writer · reader 의 판정을 바꾸지 않는다.
 * 기존 가격행이 이미 깨져 있으면 요청 오류가 아니라 {@link IllegalStateException}(500) 이다.
 */
public final class AdditionalCurrencyPricePlan {
    private final List<ProductCurrencyPrice> productDeletes;
    private final List<SkuCurrencyPrice> skuDeletes;
    private final List<ProductCurrencyPrice> productInserts;
    private final List<SkuCurrencyPrice> skuInserts;
    private final List<ProductCurrencyPrice> productUpdates;
    private final List<SkuCurrencyPrice> skuUpdates;

    private AdditionalCurrencyPricePlan(List<ProductCurrencyPrice> productDeletes, List<SkuCurrencyPrice> skuDeletes,
                                        List<ProductCurrencyPrice> productInserts, List<SkuCurrencyPrice> skuInserts,
                                        List<ProductCurrencyPrice> productUpdates, List<SkuCurrencyPrice> skuUpdates) {
        this.productDeletes = List.copyOf(productDeletes);
        this.skuDeletes = List.copyOf(skuDeletes);
        this.productInserts = List.copyOf(productInserts);
        this.skuInserts = List.copyOf(skuInserts);
        this.productUpdates = List.copyOf(productUpdates);
        this.skuUpdates = List.copyOf(skuUpdates);
    }

    public List<ProductCurrencyPrice> productDeletes() { return productDeletes; }
    public List<SkuCurrencyPrice> skuDeletes() { return skuDeletes; }
    public List<ProductCurrencyPrice> productInserts() { return productInserts; }
    public List<SkuCurrencyPrice> skuInserts() { return skuInserts; }
    public List<ProductCurrencyPrice> productUpdates() { return productUpdates; }
    public List<SkuCurrencyPrice> skuUpdates() { return skuUpdates; }

    public boolean hasDeletes() {
        return !productDeletes.isEmpty() || !skuDeletes.isEmpty();
    }

    public boolean hasInserts() {
        return !productInserts.isEmpty() || !skuInserts.isEmpty();
    }

    public boolean hasUpdates() {
        return !productUpdates.isEmpty() || !skuUpdates.isEmpty();
    }

    /** 요청에 기준통화가 있으면 거절한다. 부모 버전 CAS 전에 부를 수 있도록 따로 둔다. */
    public static void requireAdditional(CurrencyCode baseCurrency, Collection<CurrencyEdit> edits) {
        Objects.requireNonNull(baseCurrency, "baseCurrency");
        if (edits.stream().anyMatch(edit -> edit.currency() == baseCurrency)) {
            throw new Rejection(Reason.BASE_CURRENCY);
        }
    }

    /** 요청의 SKU 아이디(값 · 삭제 모두)가 이 상품의 SKU(판매 중지 · 은퇴 포함)인지 본다. */
    public static void requireOwnSkus(Set<Long> productSkuIds, Collection<CurrencyEdit> edits) {
        for (var edit : edits) {
            if (!productSkuIds.containsAll(edit.skuAmounts().keySet()) || !productSkuIds.containsAll(edit.removedSkuIds())) {
                throw new Rejection(Reason.FOREIGN_SKU);
            }
        }
    }

    /**
     * @param skuStatuses 판매 중지 · 은퇴를 포함한 이 상품의 전체 SKU 상태
     * @param productPrices 이 상품의 전체 통화 상품 가격행(기준통화 행이 있어야 한다 — 호출자가 먼저 보완한다)
     * @param skuPrices 이 상품 SKU 들의 전체 통화 SKU 가격행
     * @param ids 새 가격행 아이디 발급기
     */
    public static AdditionalCurrencyPricePlan prepare(long productId, CurrencyCode baseCurrency, Map<Long, SaleStatus> skuStatuses,
                                                      List<ProductCurrencyPrice> productPrices, List<SkuCurrencyPrice> skuPrices,
                                                      List<CurrencyEdit> edits, LongSupplier ids) {
        Objects.requireNonNull(edits, "edits");
        try {
            new PriceBook(productId, baseCurrency, skuStatuses, productPrices, skuPrices);
        } catch (IllegalArgumentException | ArithmeticException exception) {
            throw new IllegalStateException("기존 가격행 불변식이 올바르지 않습니다");
        }
        var currencies = new HashSet<CurrencyCode>();
        if (edits.stream().anyMatch(edit -> !currencies.add(edit.currency()))) {
            throw new IllegalArgumentException("같은 통화 편집이 중복됩니다");
        }
        requireAdditional(baseCurrency, edits);
        requireOwnSkus(skuStatuses.keySet(), edits);

        Map<CurrencyCode, ProductCurrencyPrice> productByCurrency = new EnumMap<>(CurrencyCode.class);
        productPrices.forEach(row -> productByCurrency.put(row.salePrice().currency(), row));
        Map<CurrencyCode, TreeMap<Long, SkuCurrencyPrice>> skuByCurrency = new EnumMap<>(CurrencyCode.class);
        skuPrices.forEach(row -> skuByCurrency.computeIfAbsent(row.additionalPrice().currency(), currency -> new TreeMap<>()).put(row.skuId(), row));
        var ordered = edits.stream().sorted(Comparator.comparing(CurrencyEdit::currency)).toList();

        // 지원 SKU 0개 판정을 가격 규칙보다 먼저 모든 통화에 대해 끝낸다 — 같은 요청은 항상 같은 코드다.
        for (var edit : ordered) {
            if (edit.removesCurrency()) {
                continue;
            }
            var supported = new TreeSet<>(skuByCurrency.getOrDefault(edit.currency(), new TreeMap<>()).keySet());
            supported.removeAll(edit.removedSkuIds());
            supported.addAll(edit.skuAmounts().keySet());
            if (supported.isEmpty()) {
                throw new Rejection(Reason.NO_SUPPORTED_SKU);
            }
        }

        var usedProductIds = new HashSet<Long>();
        productPrices.forEach(row -> usedProductIds.add(row.id()));
        var usedSkuIds = new HashSet<Long>();
        skuPrices.forEach(row -> usedSkuIds.add(row.id()));
        var productDeletes = new ArrayList<ProductCurrencyPrice>();
        var skuDeletes = new ArrayList<SkuCurrencyPrice>();
        var productInserts = new ArrayList<ProductCurrencyPrice>();
        var skuInserts = new ArrayList<SkuCurrencyPrice>();
        var productUpdates = new ArrayList<ProductCurrencyPrice>();
        var skuUpdates = new ArrayList<SkuCurrencyPrice>();
        Map<CurrencyCode, ProductCurrencyPrice> finalProducts = new EnumMap<>(productByCurrency);
        Map<CurrencyCode, TreeMap<Long, SkuCurrencyPrice>> finalSkus = new EnumMap<>(CurrencyCode.class);
        skuByCurrency.forEach((currency, rows) -> finalSkus.put(currency, new TreeMap<>(rows)));
        for (var edit : ordered) {
            var currency = edit.currency();
            var existingSkus = skuByCurrency.getOrDefault(currency, new TreeMap<>());
            var currentSkus = finalSkus.computeIfAbsent(currency, key -> new TreeMap<>());
            if (edit.removesCurrency()) {
                var existing = productByCurrency.get(currency);
                if (existing != null) {
                    productDeletes.add(existing);
                    finalProducts.remove(currency);
                }
                skuDeletes.addAll(existingSkus.values());
                currentSkus.clear();
                continue;
            }
            var existing = productByCurrency.get(currency);
            ProductCurrencyPrice product;
            // 아이디는 계획 오류(500)라 가격 규칙 판정 밖에서 발급한다.
            long productRowId = existing == null ? nextId(ids, usedProductIds) : existing.id();
            try {
                product = new ProductCurrencyPrice(productRowId, productId, Money.of(edit.salePrice(), currency),
                    edit.listPrice() == null ? null : Money.of(edit.listPrice(), currency));
            } catch (IllegalArgumentException exception) {
                throw new Rejection(Reason.PRICE_RULE);
            }
            if (existing == null) {
                productInserts.add(product);
            } else if (!product.equals(existing)) {
                productUpdates.add(product);
            }
            finalProducts.put(currency, product);
            for (long skuId : new TreeSet<>(edit.removedSkuIds())) {
                var old = existingSkus.get(skuId);
                if (old != null) {
                    skuDeletes.add(old);
                    currentSkus.remove(skuId);
                }
            }
            for (var entry : new TreeMap<>(edit.skuAmounts()).entrySet()) {
                long skuId = entry.getKey();
                var old = existingSkus.get(skuId);
                long rowId = old == null ? nextId(ids, usedSkuIds) : old.id();
                SkuCurrencyPrice row;
                try {
                    row = new SkuCurrencyPrice(rowId, skuId, Money.of(entry.getValue(), currency));
                } catch (IllegalArgumentException exception) {
                    throw new Rejection(Reason.PRICE_RULE);
                }
                if (old == null) {
                    skuInserts.add(row);
                } else if (!row.equals(old)) {
                    skuUpdates.add(row);
                }
                currentSkus.put(skuId, row);
            }
        }
        try {
            new PriceBook(productId, baseCurrency, skuStatuses, List.copyOf(finalProducts.values()),
                finalSkus.values().stream().flatMap(rows -> rows.values().stream()).toList());
        } catch (IllegalArgumentException | ArithmeticException exception) {
            throw new Rejection(Reason.PRICE_RULE);
        }
        return new AdditionalCurrencyPricePlan(productDeletes, skuDeletes, productInserts, skuInserts, productUpdates, skuUpdates);
    }

    private static long nextId(LongSupplier ids, Set<Long> used) {
        long id;
        try {
            id = ids.getAsLong();
        } catch (RuntimeException exception) {
            throw new IllegalStateException("가격행 식별자 발급에 실패했습니다");
        }
        if (id <= 0 || !used.add(id)) {
            throw new IllegalStateException("가격행 식별자가 유효하지 않거나 중복됩니다");
        }
        return id;
    }

    /**
     * 한 통화의 편집. {@code salePrice} 가 null 이면 통화 삭제이고 나머지는 비어 있어야 한다.
     * 금액은 그 통화의 최소 화폐 단위다. {@code skuAmounts} 의 키는 upsert, {@code removedSkuIds} 는 삭제할 SKU 다 — 둘은 겹치지 않는다.
     */
    public record CurrencyEdit(CurrencyCode currency, Long salePrice, Long listPrice, Map<Long, Long> skuAmounts, Set<Long> removedSkuIds) {
        public CurrencyEdit {
            Objects.requireNonNull(currency, "currency");
            skuAmounts = Map.copyOf(skuAmounts);
            removedSkuIds = Set.copyOf(removedSkuIds);
            if (salePrice == null && (listPrice != null || !skuAmounts.isEmpty() || !removedSkuIds.isEmpty())) {
                throw new IllegalArgumentException("통화 삭제에는 금액을 함께 둘 수 없습니다");
            }
            if (removedSkuIds.stream().anyMatch(skuAmounts::containsKey)) {
                throw new IllegalArgumentException("같은 SKU 를 저장과 삭제에 함께 둘 수 없습니다");
            }
        }

        public static CurrencyEdit remove(CurrencyCode currency) {
            return new CurrencyEdit(currency, null, null, Map.of(), Set.of());
        }

        public boolean removesCurrency() {
            return salePrice == null;
        }
    }

    /** 요청으로 인한 거절. 통화 · 금액 · SKU 아이디를 싣지 않는다. application 이 서비스 오류 코드로 바꾼다. */
    public enum Reason { BASE_CURRENCY, FOREIGN_SKU, NO_SUPPORTED_SKU, PRICE_RULE }

    public static final class Rejection extends RuntimeException {
        private final Reason reason;

        private Rejection(Reason reason) {
            super("추가 통화 가격 편집을 거절했습니다: " + reason.name());
            this.reason = reason;
        }

        public Reason reason() {
            return reason;
        }
    }
}
