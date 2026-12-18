package com.commercefoundry.domainlayer.product.application.service.processor;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.product.application.command.ProductCurrencyPricesUpdateCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductCurrencyPricesUpdateCommand.CurrencyChange;
import com.commercefoundry.domainlayer.product.application.command.ProductCurrencyPricesUpdateCommand.Pricing;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.exception.ProductPriceErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductPriceException;
import com.commercefoundry.domainlayer.product.application.port.out.PriceBookRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.SkuRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.AdditionalCurrencyPricePlan;
import com.commercefoundry.domainlayer.product.domain.model.LegacyPriceSnapshot;
import com.commercefoundry.domainlayer.product.domain.model.LegacyPriceWritePlan;
import com.commercefoundry.domainlayer.product.domain.model.ProductCurrencyPrice;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.domainlayer.product.domain.model.SkuCurrencyPrice;
import com.commercefoundry.domainlayer.product.support.ProductFixtures;
import com.commercefoundry.global.properties.AdditionalCurrencyPricingProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** 추가 통화 병합 편집 Processor (#20 B2) — 단계 순서 · 거절 단계 · 오류 코드 매핑 · 플래그. */
class ProductCurrencyPriceUpdateProcessorTest {

    private static final long PRODUCT_ID = 7L;
    private static final long ACTOR = 99L;

    private final ProductRepositoryPort products = mock(ProductRepositoryPort.class);
    private final SkuRepositoryPort skus = mock(SkuRepositoryPort.class);
    private final PriceBookRepositoryPort prices = mock(PriceBookRepositoryPort.class);
    private final LegacyPriceWriteProcessor legacyPrices = mock(LegacyPriceWriteProcessor.class);
    private final SnowflakeIdGenerator ids = mock(SnowflakeIdGenerator.class);
    /** 기준통화 처리 조율기는 목이라 계획 내용은 쓰이지 않는다 — prepare 가 돌려준 계획을 write 에 넘기는지만 본다. */
    private final LegacyPriceWritePlan legacyPlan = LegacyPriceWritePlan.prepareNew(
        new LegacyPriceSnapshot(1, Money.of(0, KRW), null, List.of()), List.of(), List.of(), () -> 1L);

    private ProductCurrencyPriceUpdateProcessor processor(boolean enabled) {
        var properties = new AdditionalCurrencyPricingProperties(enabled);
        return new ProductCurrencyPriceUpdateProcessor(products, skus, prices, legacyPrices,
            new ProductCurrencyPriceQueryProcessor(products, skus, prices, properties), ids);
    }

    @BeforeEach
    void givenProductWithUsd() {
        given(products.findAllByIdsIncludingHidden(List.of(PRODUCT_ID))).willReturn(List.of(ProductFixtures.product(PRODUCT_ID)));
        given(skus.findAllByProductId(PRODUCT_ID)).willReturn(List.of(
            ProductFixtures.sku(71, PRODUCT_ID, "", 0, SaleStatus.ON_SALE),
            ProductFixtures.sku(72, PRODUCT_ID, "", 3_000, SaleStatus.ON_SALE),
            ProductFixtures.sku(73, PRODUCT_ID, "", 0, SaleStatus.STOP_SELLING)));
        given(prices.findProductPrices(List.of(PRODUCT_ID))).willReturn(List.of(
            new ProductCurrencyPrice(1, PRODUCT_ID, Money.of(ProductFixtures.BASE_PRICE, KRW), Money.of(ProductFixtures.LIST_PRICE, KRW)),
            new ProductCurrencyPrice(2, PRODUCT_ID, Money.of(1237, USD), null)));
        given(prices.findSkuPrices(anyCollection())).willReturn(List.of(
            skuPrice(11, 71, 0, KRW), skuPrice(12, 72, 3_000, KRW), skuPrice(13, 73, 0, KRW),
            skuPrice(21, 71, 0, USD), skuPrice(22, 72, 350, USD)));
        given(legacyPrices.prepare(any(), any())).willReturn(legacyPlan);
        given(ids.generateId()).willReturn(5001L);
    }

    @Test
    @DisplayName("성공 순서 — 상품 · 버전 대조 → CAS → SKU → 기준통화 처리(prepare → write) → 가격행 → 삭제 → 추가 → 수정 → 응답")
    void stepsRunInOrder() {
        var info = processor(true).update(command(0, change(USD, new Pricing(1299, null, Map.of(73L, 100L), Set.of(72L)))));

        var order = inOrder(products, skus, legacyPrices, prices);
        order.verify(products).findAllByIdsIncludingHidden(List.of(PRODUCT_ID));
        order.verify(products).bumpVersion(PRODUCT_ID, 0L);
        order.verify(products).findAllByIdsIncludingHidden(List.of(PRODUCT_ID));
        order.verify(skus).findAllByProductId(PRODUCT_ID);
        order.verify(legacyPrices).prepare(any(), any());
        order.verify(legacyPrices).write(legacyPlan);
        order.verify(prices).findProductPrices(List.of(PRODUCT_ID));
        order.verify(prices).findSkuPrices(anyCollection());
        order.verify(prices).deleteAll(List.of(), List.of(skuPrice(22, 72, 350, USD)));
        order.verify(prices).insertAll(List.of(), List.of(skuPrice(5001, 73, 100, USD)));
        order.verify(prices).updateAll(List.of(new ProductCurrencyPrice(2, PRODUCT_ID, Money.of(1299, USD), null)), List.of());
        order.verify(products).findAllByIdsIncludingHidden(List.of(PRODUCT_ID));
        assertThat(info.productId()).isEqualTo(PRODUCT_ID);
        assertThat(info.editableCurrencies()).containsExactly(USD);
    }

    @Test
    @DisplayName("바뀐 행이 없는 유효한 요청도 CAS 로 버전을 올리고 가격행은 쓰지 않는다")
    void noopStillBumpsVersion() {
        processor(true).update(command(0, change(USD, new Pricing(1237, null, Map.of(71L, 0L), Set.of()))));

        verify(products).bumpVersion(PRODUCT_ID, 0L);
        verify(prices, never()).deleteAll(any(), any());
        verify(prices, never()).insertAll(any(), any());
        verify(prices, never()).updateAll(any(), any());
    }

    @Test
    @DisplayName("플래그가 꺼지면 409 PRODUCT_PRICE_001 이고 아무것도 읽지 않는다")
    void disabledFlag() {
        assertPriceError(() -> processor(false).update(command(0, change(USD, null))), ProductPriceErrorCode.ADMIN_EDIT_DISABLED);
        verifyNoInteractions(products, skus, prices, legacyPrices);
    }

    @Test
    @DisplayName("없거나 삭제된 상품 404 PRODUCT_001, 버전 불일치 409 PRODUCT_010 — CAS 전에 끝난다")
    void productAndVersion() {
        given(products.findAllByIdsIncludingHidden(List.of(PRODUCT_ID))).willReturn(List.of(ProductFixtures.deletedProduct(PRODUCT_ID)));
        assertThatThrownBy(() -> processor(true).update(command(0, change(USD, null))))
            .isInstanceOfSatisfying(ProductException.class, error -> assertThat(error.getErrorCode()).isEqualTo(ProductErrorCode.NOT_FOUND_PRODUCT));
        given(products.findAllByIdsIncludingHidden(List.of(PRODUCT_ID))).willReturn(List.of(ProductFixtures.product(PRODUCT_ID)));
        assertThatThrownBy(() -> processor(true).update(command(1, change(USD, null))))
            .isInstanceOfSatisfying(ProductException.class, error -> assertThat(error.getErrorCode()).isEqualTo(ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT));
        verify(products, never()).bumpVersion(anyLong(), anyLong());
    }

    @Test
    @DisplayName("기준통화 편집은 CAS 전에 400 PRODUCT_PRICE_002 다")
    void baseCurrencyBeforeCas() {
        assertPriceError(() -> processor(true).update(command(0, change(KRW, null))), ProductPriceErrorCode.BASE_CURRENCY_NOT_EDITABLE);
        verify(products, never()).bumpVersion(anyLong(), anyLong());
        verifyNoInteractions(skus, prices, legacyPrices);
    }

    @Test
    @DisplayName("소속 밖 SKU 는 CAS 뒤 전체 SKU 를 읽고 400 PRODUCT_PRICE_003 이다 — 기준통화 처리 전에 끝난다")
    void foreignSkuAfterCas() {
        assertPriceError(() -> processor(true).update(command(0, change(USD, new Pricing(1237, null, Map.of(), Set.of(999L))))),
            ProductPriceErrorCode.SKU_NOT_IN_PRODUCT);
        verify(products).bumpVersion(PRODUCT_ID, 0L);
        verifyNoInteractions(legacyPrices, prices);
    }

    @Test
    @DisplayName("지원 SKU 0개(004) · 가격 규칙(005)은 계획에서 끝나 가격행을 쓰지 않는다")
    void planRejectionsWriteNothing() {
        assertPriceError(() -> processor(true).update(command(0, change(USD, new Pricing(1237, null, Map.of(), Set.of(71L, 72L))))),
            ProductPriceErrorCode.NO_SUPPORTED_SKU);
        assertPriceError(() -> processor(true).update(command(0, change(USD, new Pricing(1237, 1237L, Map.of(), Set.of())))),
            ProductPriceErrorCode.PRICE_RULE_VIOLATED);
        verify(prices, never()).deleteAll(any(), any());
        verify(prices, never()).insertAll(any(), any());
        verify(prices, never()).updateAll(any(), any());
    }

    @Test
    @DisplayName("PRICE_BOOK 모드의 기준행 누락 같은 내부 오류는 업무 코드로 바꾸지 않는다(500, 전체 롤백)")
    void internalErrorsPropagate() {
        var missing = new IllegalStateException("기준통화 가격행이 없습니다");
        given(legacyPrices.prepare(any(), any())).willThrow(missing);

        assertThatThrownBy(() -> processor(true).update(command(0, change(USD, null)))).isSameAs(missing);
        verify(prices, never()).deleteAll(any(), any());
    }

    @ParameterizedTest
    @EnumSource(AdditionalCurrencyPricePlan.Reason.class)
    @DisplayName("계획의 거절 이유는 하나씩 PRODUCT_PRICE_002~005 로 바뀐다")
    void reasonMapping(AdditionalCurrencyPricePlan.Reason reason) {
        var expected = switch (reason) {
            case BASE_CURRENCY -> "PRODUCT_PRICE_002";
            case FOREIGN_SKU -> "PRODUCT_PRICE_003";
            case NO_SUPPORTED_SKU -> "PRODUCT_PRICE_004";
            case PRICE_RULE -> "PRODUCT_PRICE_005";
        };
        assertThat(ProductCurrencyPriceUpdateProcessor.errorCodeOf(reason).getCode()).isEqualTo(expected);
    }

    @Test
    @DisplayName("조회는 판매 중지를 포함한 전체 SKU 를 아이디 순으로 싣고, 행 없는 SKU 는 추가금 null 이며 기준통화는 싣지 않는다")
    void readShape() {
        var info = new ProductCurrencyPriceQueryProcessor(products, skus, prices, new AdditionalCurrencyPricingProperties(true)).get(PRODUCT_ID);

        assertThat(info.version()).isZero();
        assertThat(info.baseCurrency()).isEqualTo(KRW);
        assertThat(info.currencyPrices()).singleElement().satisfies(usd -> {
            assertThat(usd.currency()).isEqualTo(USD);
            assertThat(usd.salePrice()).isEqualTo(Money.of(1237, USD));
            assertThat(usd.listPrice()).isNull();
            assertThat(usd.skus()).extracting(sku -> sku.skuId()).containsExactly(71L, 72L, 73L);
            assertThat(usd.skus()).extracting(sku -> sku.additionalPrice()).containsExactly(Money.of(0, USD), Money.of(350, USD), null);
        });
        assertPriceError(() -> new ProductCurrencyPriceQueryProcessor(products, skus, prices, new AdditionalCurrencyPricingProperties(null)).get(PRODUCT_ID),
            ProductPriceErrorCode.ADMIN_EDIT_DISABLED);
    }

    private static ProductCurrencyPricesUpdateCommand command(long version, CurrencyChange... changes) {
        return new ProductCurrencyPricesUpdateCommand(PRODUCT_ID, version, ACTOR, new ArrayList<>(List.of(changes)));
    }

    private static CurrencyChange change(CurrencyCode currency, Pricing pricing) {
        return new CurrencyChange(currency, pricing);
    }

    private static SkuCurrencyPrice skuPrice(long id, long skuId, long amount, CurrencyCode currency) {
        return new SkuCurrencyPrice(id, skuId, Money.of(amount, currency));
    }

    private static void assertPriceError(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, ProductPriceErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ProductPriceException.class, error -> assertThat(error.getErrorCode()).isEqualTo(code));
    }
}
