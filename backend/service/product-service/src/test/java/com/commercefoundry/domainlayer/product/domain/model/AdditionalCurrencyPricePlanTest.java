package com.commercefoundry.domainlayer.product.domain.model;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.product.domain.model.AdditionalCurrencyPricePlan.CurrencyEdit;
import com.commercefoundry.domainlayer.product.domain.model.AdditionalCurrencyPricePlan.Reason;
import com.commercefoundry.domainlayer.product.domain.model.AdditionalCurrencyPricePlan.Rejection;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 추가 통화 병합 편집 계획 (#20 B2) — 병합 의미 · 지원 SKU 0개 거절 · zero SKU · 기준통화 보호 · 판정 순서. */
class AdditionalCurrencyPricePlanTest {

    private static final long PRODUCT = 1;
    private static final Map<Long, SaleStatus> STATUSES = Map.of(10L, SaleStatus.ON_SALE, 11L, SaleStatus.ON_SALE, 12L, SaleStatus.STOP_SELLING);
    private static final List<ProductCurrencyPrice> KRW_PRODUCT = List.of(product(101, KRW, 50_000, null));
    private static final List<SkuCurrencyPrice> KRW_SKUS = List.of(sku(201, 10, KRW, 0), sku(202, 11, KRW, 3_000), sku(203, 12, KRW, 5_000));

    @Test
    @DisplayName("새 통화는 상품 행과 보낸 SKU 행만 INSERT 하고 보내지 않은 SKU 는 미지원으로 둔다 — 0 은 실제 0 이다")
    void newCurrencyInsertsOnlyRequestedRows() {
        var ids = new AtomicLong(1000);
        var plan = prepare(KRW_PRODUCT, KRW_SKUS, List.of(save(USD, 1237, 1500L, Map.of(10L, 0L, 11L, 350L), Set.of())), ids::incrementAndGet);

        assertThat(plan.productInserts()).containsExactly(product(1001, USD, 1237, 1500L));
        assertThat(plan.skuInserts()).containsExactly(sku(1002, 10, USD, 0), sku(1003, 11, USD, 350));
        assertThat(plan.productUpdates()).isEmpty();
        assertThat(plan.skuUpdates()).isEmpty();
        assertThat(plan.hasDeletes()).isFalse();
    }

    @Test
    @DisplayName("기존 통화 편집 — 키 없는 SKU 는 보존, 값은 기존 행 아이디로 수정, 같은 값은 쓰지 않음, null 은 그 SKU 행만 삭제, 정가 생략은 정가 삭제")
    void mergeKeepsMissingKeysAndDeletesNullEntries() {
        var products = List.of(KRW_PRODUCT.getFirst(), product(102, USD, 1237, 1500L));
        var skus = new ArrayList<>(KRW_SKUS);
        skus.addAll(List.of(sku(301, 10, USD, 0), sku(302, 11, USD, 350), sku(303, 12, USD, 900)));
        var ids = new AtomicLong(1000);

        var plan = prepare(products, skus, List.of(save(USD, 1299, null, Map.of(11L, 350L, 12L, 950L), Set.of())), ids::incrementAndGet);
        assertThat(plan.productUpdates()).containsExactly(product(102, USD, 1299, null));
        assertThat(plan.skuUpdates()).as("같은 값(11)은 쓰지 않는다").containsExactly(sku(303, 12, USD, 950));
        assertThat(plan.hasInserts()).isFalse();
        assertThat(plan.hasDeletes()).isFalse();
        assertThat(ids.get()).as("기존 행은 아이디를 새로 받지 않는다").isEqualTo(1000);

        var removal = prepare(products, skus, List.of(save(USD, 1237, 1500L, Map.of(), Set.of(11L, 12L))), ids::incrementAndGet);
        assertThat(removal.skuDeletes()).containsExactly(sku(302, 11, USD, 350), sku(303, 12, USD, 900));
        assertThat(removal.productUpdates()).as("같은 판매가 · 정가는 쓰지 않는다").isEmpty();
        assertThat(removal.hasInserts()).isFalse();
    }

    @Test
    @DisplayName("통화 삭제는 그 통화의 상품 행과 SKU 행 전부를 지운다. 없는 통화 · 없는 SKU 행의 null 은 오류가 아니라 아무 일도 없다")
    void currencyRemovalDeletesAllRowsAndMissingIsNoop() {
        var products = List.of(KRW_PRODUCT.getFirst(), product(102, USD, 1237, null));
        var skus = new ArrayList<>(KRW_SKUS);
        skus.addAll(List.of(sku(301, 10, USD, 0), sku(303, 12, USD, 900)));

        var plan = prepare(products, skus, List.of(CurrencyEdit.remove(USD)), noIds());
        assertThat(plan.productDeletes()).containsExactly(product(102, USD, 1237, null));
        assertThat(plan.skuDeletes()).containsExactly(sku(301, 10, USD, 0), sku(303, 12, USD, 900));
        assertThat(plan.hasInserts() || plan.hasUpdates()).isFalse();

        var missing = prepare(KRW_PRODUCT, KRW_SKUS, List.of(CurrencyEdit.remove(USD)), noIds());
        assertThat(missing.hasDeletes() || missing.hasInserts() || missing.hasUpdates()).isFalse();
        var missingSku = prepare(products, skus, List.of(save(USD, 1237, null, Map.of(), Set.of(11L))), noIds());
        assertThat(missingSku.hasDeletes() || missingSku.hasInserts() || missingSku.hasUpdates()).isFalse();
    }

    @Test
    @DisplayName("편집한 통화의 지원 SKU 가 0개가 되면 거절한다 — 새 통화에 SKU 없음, 마지막 행 null 삭제 모두. 통째 삭제만 0개를 허용한다")
    void rejectsEditedCurrencyWithoutSupportedSku() {
        assertReason(() -> prepare(KRW_PRODUCT, KRW_SKUS, List.of(save(USD, 1237, null, Map.of(), Set.of())), new AtomicLong(1)::incrementAndGet),
            Reason.NO_SUPPORTED_SKU);
        var products = List.of(KRW_PRODUCT.getFirst(), product(102, USD, 1237, null));
        var skus = new ArrayList<>(KRW_SKUS);
        skus.add(sku(301, 10, USD, 0));
        assertReason(() -> prepare(products, skus, List.of(save(USD, 1237, null, Map.of(), Set.of(10L))), noIds()), Reason.NO_SUPPORTED_SKU);
        assertThat(prepare(products, skus, List.of(CurrencyEdit.remove(USD)), noIds()).skuDeletes()).hasSize(1);
    }

    @Test
    @DisplayName("판매중 지원 SKU 에 추가금 0 이 없거나 정가 ≤ 판매가면 가격 규칙 거절이다. 판매 중지 SKU 만 0 이어도 판매중 SKU 가 0 이 아니면 거절한다")
    void priceRules() {
        var ids = new AtomicLong(1000);
        assertReason(() -> prepare(KRW_PRODUCT, KRW_SKUS, List.of(save(USD, 1237, null, Map.of(10L, 100L, 11L, 350L), Set.of())), ids::incrementAndGet),
            Reason.PRICE_RULE);
        assertReason(() -> prepare(KRW_PRODUCT, KRW_SKUS, List.of(save(USD, 1237, null, Map.of(10L, 100L, 12L, 0L), Set.of())), ids::incrementAndGet),
            Reason.PRICE_RULE);
        assertReason(() -> prepare(KRW_PRODUCT, KRW_SKUS, List.of(save(USD, 1237, 1237L, Map.of(10L, 0L), Set.of())), ids::incrementAndGet),
            Reason.PRICE_RULE);
        // 판매 중지 SKU 만 지원하면 판매중 집합이 비어 zero 조건이 없다 — 기존 writer 와 같은 규칙이다
        assertThat(prepare(KRW_PRODUCT, KRW_SKUS, List.of(save(USD, 0, null, Map.of(12L, 700L), Set.of())), ids::incrementAndGet).skuInserts())
            .extracting(SkuCurrencyPrice::skuId).containsExactly(12L);
    }

    @Test
    @DisplayName("SKU 행 null 삭제로 판매중 zero SKU 를 잃어도 가격 규칙 거절이다 — 남은 판매중 SKU 에 0 이 없다")
    void removingZeroSkuViolatesRule() {
        var products = List.of(KRW_PRODUCT.getFirst(), product(102, USD, 1237, null));
        var skus = new ArrayList<>(KRW_SKUS);
        skus.addAll(List.of(sku(301, 10, USD, 0), sku(302, 11, USD, 350)));
        assertReason(() -> prepare(products, skus, List.of(save(USD, 1237, null, Map.of(), Set.of(10L))), noIds()), Reason.PRICE_RULE);
    }

    @Test
    @DisplayName("기준통화 편집 · 삭제는 거절한다. 다른 상품 · 없는 SKU 는 값이든 삭제든 거절한다. 판정 순서는 기준통화 → 소속 → 0개 → 가격 규칙이다")
    void baseCurrencyAndForeignSkuAndOrder() {
        assertReason(() -> prepare(KRW_PRODUCT, KRW_SKUS, List.of(CurrencyEdit.remove(KRW)), noIds()), Reason.BASE_CURRENCY);
        assertReason(() -> prepare(KRW_PRODUCT, KRW_SKUS, List.of(save(KRW, 1, null, Map.of(10L, 0L), Set.of())), noIds()), Reason.BASE_CURRENCY);
        assertReason(() -> prepare(KRW_PRODUCT, KRW_SKUS, List.of(save(USD, 1237, null, Map.of(10L, 0L, 99L, 0L), Set.of())), noIds()),
            Reason.FOREIGN_SKU);
        assertReason(() -> prepare(KRW_PRODUCT, KRW_SKUS, List.of(save(USD, 1237, null, Map.of(10L, 0L), Set.of(99L))), noIds()), Reason.FOREIGN_SKU);
        // 같은 요청에 0개(USD)와 기준통화(KRW)가 함께 있으면 기준통화가 먼저다
        assertReason(() -> prepare(KRW_PRODUCT, KRW_SKUS, List.of(save(USD, 1237, null, Map.of(), Set.of()), CurrencyEdit.remove(KRW)), noIds()),
            Reason.BASE_CURRENCY);
        // 0개와 가격 규칙(정가 ≤ 판매가)이 함께면 0개가 먼저다
        assertReason(() -> prepare(KRW_PRODUCT, KRW_SKUS, List.of(save(USD, 1237, 1L, Map.of(), Set.of())), noIds()), Reason.NO_SUPPORTED_SKU);
        // USD 기준 상품이면 KRW 가 추가 통화다
        var usdBase = prepare(List.of(product(101, USD, 1000, null)), List.of(sku(201, 10, USD, 0), sku(202, 11, USD, 0), sku(203, 12, USD, 0)),
            List.of(save(KRW, 13_000, null, Map.of(10L, 0L), Set.of())), new AtomicLong(1)::incrementAndGet);
        assertThat(usdBase.productInserts()).extracting(row -> row.salePrice().currency()).containsExactly(KRW);
    }

    @Test
    @DisplayName("기존 가격행이 이미 깨졌으면 요청 오류가 아니라 내부 오류(IllegalStateException)다. 아이디 발급 실패 · 중복도 내부 오류다")
    void brokenCurrentStateAndIdFailuresAreInternal() {
        assertThatThrownBy(() -> prepare(List.of(), KRW_SKUS, List.of(CurrencyEdit.remove(USD)), noIds()))
            .isExactlyInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> prepare(KRW_PRODUCT, KRW_SKUS, List.of(save(USD, 1, null, Map.of(10L, 0L), Set.of())), () -> 101L))
            .isExactlyInstanceOf(IllegalStateException.class).hasMessage("가격행 식별자가 유효하지 않거나 중복됩니다");
        LongSupplier failing = () -> {
            throw new IllegalArgumentException("발급기 장애");
        };
        assertThatThrownBy(() -> prepare(KRW_PRODUCT, KRW_SKUS, List.of(save(USD, 1, null, Map.of(10L, 0L), Set.of())), failing))
            .isExactlyInstanceOf(IllegalStateException.class).hasMessage("가격행 식별자 발급에 실패했습니다");
    }

    @Test
    @DisplayName("편집 입력 계약 — 통화 삭제에 금액을 둘 수 없고, 같은 SKU 를 저장 · 삭제에 함께 둘 수 없고, 같은 통화를 두 번 둘 수 없다")
    void editContract() {
        assertThatThrownBy(() -> new CurrencyEdit(USD, null, 1L, Map.of(), Set.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CurrencyEdit(USD, 1L, null, Map.of(10L, 0L), Set.of(10L))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> prepare(KRW_PRODUCT, KRW_SKUS, List.of(CurrencyEdit.remove(USD), CurrencyEdit.remove(USD)), noIds()))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("거절 메시지에 통화 · 금액 · SKU 아이디를 싣지 않는다")
    void rejectionCarriesNoValues() {
        assertThatThrownBy(() -> prepare(KRW_PRODUCT, KRW_SKUS, List.of(save(USD, 1237, null, Map.of(10L, 0L, 99L, 0L), Set.of())), noIds()))
            .isInstanceOfSatisfying(Rejection.class, rejection -> assertThat(rejection.getMessage()).doesNotContain("99", "USD", "1237"));
    }

    private static AdditionalCurrencyPricePlan prepare(List<ProductCurrencyPrice> products, List<SkuCurrencyPrice> skus, List<CurrencyEdit> edits,
                                                       LongSupplier ids) {
        CurrencyCode base = products.isEmpty() ? KRW : products.stream().filter(row -> row.id() == 101).findFirst().orElseThrow().salePrice().currency();
        return AdditionalCurrencyPricePlan.prepare(PRODUCT, base, STATUSES, products, skus, edits, ids);
    }

    private static void assertReason(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, Reason reason) {
        assertThatThrownBy(call).isInstanceOfSatisfying(Rejection.class, rejection -> assertThat(rejection.reason()).isEqualTo(reason));
    }

    private static CurrencyEdit save(CurrencyCode currency, long sale, Long list, Map<Long, Long> amounts, Set<Long> removed) {
        return new CurrencyEdit(currency, sale, list, amounts, removed);
    }

    private static ProductCurrencyPrice product(long id, CurrencyCode currency, long sale, Long list) {
        return new ProductCurrencyPrice(id, PRODUCT, Money.of(sale, currency), list == null ? null : Money.of(list, currency));
    }

    private static SkuCurrencyPrice sku(long id, long skuId, CurrencyCode currency, long amount) {
        return new SkuCurrencyPrice(id, skuId, Money.of(amount, currency));
    }

    private static LongSupplier noIds() {
        return () -> {
            throw new AssertionError("아이디를 발급하지 않아야 한다");
        };
    }
}
