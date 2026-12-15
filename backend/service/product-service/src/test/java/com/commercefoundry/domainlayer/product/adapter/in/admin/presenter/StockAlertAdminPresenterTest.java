package com.commercefoundry.domainlayer.product.adapter.in.admin.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.product.application.info.StockAlertInfo;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.domainlayer.product.domain.model.StockAlertThresholdBasis;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

class StockAlertAdminPresenterTest {

    private static final Instant NOW = Instant.parse("2026-12-15T00:00:00Z");
    private final StockAlertAdminPresenter presenter = new StockAlertAdminPresenter();

    @Test
    @DisplayName("정책 응답은 판매 속도 opt-in 을 싣고 아이디를 문자열로 바꾼다")
    void policyResponseCarriesVelocityFlag() {
        var response = presenter.toPolicyResponse(new StockAlertInfo.Policy(4611686018427387904L, true, 3L, true, NOW));
        assertThat(response.skuId()).isEqualTo("4611686018427387904");
        assertThat(response.velocityThresholdEnabled()).isTrue();
        assertThat(presenter.toPolicyResponse(new StockAlertInfo.Policy(1, false, null, false, null)).velocityThresholdEnabled()).isFalse();
    }

    @Test
    @DisplayName("목록 항목은 적용 · 고정 · 판매 속도 기준과 기준 출처 metadata 를 싣는다")
    void itemCarriesThresholdBreakdown() {
        var velocity = new StockAlertInfo.LowStock(11, 22, "상품", "", 2, 5, 1, 5L, StockAlertThresholdBasis.SALES_VELOCITY, true,
            SaleStatus.ON_SALE, SaleStatus.STOP_SELLING, NOW);
        var fixed = new StockAlertInfo.LowStock(12, 22, "상품", "7", 0, 1, 1, null, StockAlertThresholdBasis.FIXED, false,
            SaleStatus.ON_SALE, SaleStatus.ON_SALE, NOW);
        var page = presenter.toPageResponse(new PageImpl<>(List.of(velocity, fixed), PageRequest.of(0, 20), 2));

        var first = page.contents().getFirst();
        assertThat(first.skuId()).isEqualTo("11");
        assertThat(first.productId()).isEqualTo("22");
        assertThat(first.thresholdQuantity()).isEqualTo(5);
        assertThat(first.configuredThresholdQuantity()).isEqualTo(1);
        assertThat(first.velocityThresholdQuantity()).isEqualTo(5L);
        assertThat(first.thresholdBasis().code()).isEqualTo("SALES_VELOCITY");
        assertThat(first.skuSaleStatus().code()).isEqualTo("STOP_SELLING");
        var second = page.contents().get(1);
        assertThat(second.velocityThresholdQuantity()).isNull();
        assertThat(second.thresholdBasis().code()).isEqualTo("FIXED");
        assertThat(page.totalElements()).isEqualTo(2);
    }
}
