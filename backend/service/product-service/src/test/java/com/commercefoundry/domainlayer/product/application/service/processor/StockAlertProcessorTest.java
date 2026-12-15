package com.commercefoundry.domainlayer.product.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ReorderSnapshotPort;
import com.commercefoundry.domainlayer.product.application.port.out.SkuRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.StockAlertPolicyRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.query.StockAlertQueryResult;
import com.commercefoundry.domainlayer.product.application.port.out.query.StockReorderQueryResult;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.domainlayer.product.domain.model.Sku;
import com.commercefoundry.domainlayer.product.domain.model.StockAlertPolicy;
import com.commercefoundry.domainlayer.product.domain.model.StockAlertThresholdBasis;
import com.commercefoundry.global.properties.StockAlertVelocityThresholdProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;

/** 판매 속도 기준(#229 B안)의 스냅숏 신선도 판정 · 행 변환 · opt-in 유지 규칙. 실제 쿼리는 흐름 · PostgreSQL 시험이 본다. */
class StockAlertProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-15T00:00:00Z");
    private static final Duration MAX_AGE = Duration.ofHours(6);

    private final SkuRepositoryPort skus = mock(SkuRepositoryPort.class);
    private final ProductRepositoryPort products = mock(ProductRepositoryPort.class);
    private final StockAlertPolicyRepositoryPort policies = mock(StockAlertPolicyRepositoryPort.class);
    private final ReorderSnapshotPort snapshots = mock(ReorderSnapshotPort.class);
    private final StockAlertProcessor processor = new StockAlertProcessor(skus, products, policies, snapshots,
        new StockAlertVelocityThresholdProperties(MAX_AGE), Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    @DisplayName("스냅숏 상태 행이 없으면 판매 속도 기준을 쓰지 않는다")
    void missingSnapshotUsesFixedOnly() {
        given(snapshots.findState()).willReturn(Optional.empty());
        givenEmptyPage();
        processor.getLowStocks(0, 20);
        verify(policies).findLowStocks(0, 20, false);
    }

    @Test
    @DisplayName("계산 시각이 정확히 지금 − 최대 경과면 신선하다(경계 포함)")
    void snapshotExactlyAtMaxAgeIsFresh() {
        givenCalculatedAt(NOW.minus(MAX_AGE));
        givenEmptyPage();
        processor.getLowStocks(0, 20);
        verify(policies).findLowStocks(0, 20, true);
    }

    @Test
    @DisplayName("계산 시각이 최대 경과보다 1마이크로초라도 오래되면 고정 기준만 쓴다")
    void snapshotJustOlderThanMaxAgeIsStale() {
        givenCalculatedAt(NOW.minus(MAX_AGE).minusNanos(1_000));
        givenEmptyPage();
        processor.getLowStocks(0, 20);
        verify(policies).findLowStocks(0, 20, false);
    }

    @Test
    @DisplayName("커서 조회도 같은 신선도 판정을 넘긴다")
    void cursorUsesSameFreshness() {
        givenCalculatedAt(NOW);
        given(policies.findLowStocksAfter(0, 3, true)).willReturn(List.of());
        assertThat(processor.getLowStocksAfter(0, 2).contents()).isEmpty();
        verify(policies).findLowStocksAfter(0, 3, true);

        givenCalculatedAt(NOW.minus(Duration.ofDays(1)));
        processor.getLowStocksAfter(0, 2);
        verify(policies).findLowStocksAfter(0, 3, false);
    }

    @Test
    @DisplayName("행의 적용 · 고정 · 판매 속도 기준을 그대로 옮기고 기준 출처를 정한다")
    void rowsCarryThresholdBreakdownAndBasis() {
        givenCalculatedAt(NOW);
        given(policies.findLowStocks(0, 20, true)).willReturn(new PageImpl<>(List.of(row(1, 5, 2, 5L), row(2, 2, 2, 1L), row(3, 2, 2, null))));
        var stocks = processor.getLowStocks(0, 20).getContent();
        assertThat(stocks).extracting(stock -> stock.thresholdQuantity(), stock -> stock.configuredThresholdQuantity(), stock -> stock.velocityThresholdQuantity(),
                stock -> stock.thresholdBasis())
            .containsExactly(
                tuple(5L, 2L, 5L, StockAlertThresholdBasis.SALES_VELOCITY),
                tuple(2L, 2L, 1L, StockAlertThresholdBasis.FIXED),
                tuple(2L, 2L, null, StockAlertThresholdBasis.FIXED));
    }

    @Test
    @DisplayName("opt-in 값이 없으면 SKU 잠금 뒤 기존 정책을 읽어 유지한다")
    void omittedVelocityFlagReadsCurrentPolicyInsideLock() {
        givenLockableSku();
        given(policies.findBySkuId(1)).willReturn(Optional.of(new StockAlertPolicy(1, 2, true, NOW)));
        given(policies.save(any())).willAnswer(invocation -> invocation.getArgument(0));

        var policy = processor.setPolicy(1, 4, null);

        assertThat(policy.velocityThresholdEnabled()).isTrue();
        assertThat(policy.thresholdQuantity()).isEqualTo(4L);
        var order = inOrder(skus, policies);
        order.verify(skus).findByIdForUpdate(1);
        order.verify(policies).findBySkuId(1);
        order.verify(policies).save(StockAlertPolicy.configure(1, 4, true));
    }

    @Test
    @DisplayName("opt-in 값이 오면 기존 정책을 읽지 않고 그 값으로 저장한다. 미설정 조회는 opt-in false 다")
    void explicitVelocityFlagSkipsCurrentPolicyRead() {
        givenLockableSku();
        given(policies.save(any())).willAnswer(invocation -> invocation.getArgument(0));
        assertThat(processor.setPolicy(1, 4, false).velocityThresholdEnabled()).isFalse();
        verify(policies, never()).findBySkuId(anyLong());

        Sku sku = mock(Sku.class);
        given(sku.productId()).willReturn(10L);
        given(skus.findAllByIds(List.of(2L))).willReturn(List.of(sku));
        given(policies.findBySkuId(2)).willReturn(Optional.empty());
        var unset = processor.getPolicy(2);
        assertThat(unset.enabled()).isFalse();
        assertThat(unset.velocityThresholdEnabled()).isFalse();
    }

    private void givenLockableSku() {
        Sku sku = mock(Sku.class);
        given(sku.productId()).willReturn(10L);
        given(skus.findByIdForUpdate(1)).willReturn(Optional.of(sku));
        given(products.findAllByIdsIncludingHidden(List.of(10L))).willReturn(List.of(mock(Product.class)));
    }

    private void givenCalculatedAt(Instant calculatedAt) {
        given(snapshots.findState()).willReturn(Optional.of(new StockReorderQueryResult.SnapshotState(calculatedAt, 28, null, 7, 14)));
    }

    private void givenEmptyPage() {
        given(policies.findLowStocks(anyInt(), anyInt(), anyBoolean())).willReturn(Page.empty());
    }

    private static StockAlertQueryResult row(long skuId, long applied, long configured, Long velocity) {
        return new StockAlertQueryResult(skuId, 10, "상품", "", 0, applied, configured, velocity, true, SaleStatus.ON_SALE, SaleStatus.ON_SALE, NOW);
    }
}
