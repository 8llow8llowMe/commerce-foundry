package com.commercefoundry.domainlayer.product.adapter.in.internal.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.product.application.info.StockAlertInfo;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.domainlayer.product.domain.model.StockAlertThresholdBasis;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class StockAlertInternalPresenterTest {

    private static final Instant NOW = Instant.parse("2026-12-15T00:00:00Z");

    @Test
    @DisplayName("internal 항목도 적용 · 고정 · 판매 속도 기준과 기준 출처를 싣고 커서는 문자열이다")
    void itemCarriesThresholdBreakdown() {
        var stock = new StockAlertInfo.LowStock(11, 22, "상품", "", 2, 5, 1, 5L, StockAlertThresholdBasis.SALES_VELOCITY, true,
            SaleStatus.ON_SALE, SaleStatus.ON_SALE, NOW);
        var response = new StockAlertInternalPresenter().toResponse(NOW, new StockAlertInfo.Scan(List.of(stock), true, 11L));

        var item = response.contents().getFirst();
        assertThat(item.skuId()).isEqualTo("11");
        assertThat(item.thresholdQuantity()).isEqualTo(5);
        assertThat(item.configuredThresholdQuantity()).isEqualTo(1);
        assertThat(item.velocityThresholdQuantity()).isEqualTo(5L);
        assertThat(item.thresholdBasis().code()).isEqualTo("SALES_VELOCITY");
        assertThat(response.nextAfterSkuId()).isEqualTo("11");
    }
}
