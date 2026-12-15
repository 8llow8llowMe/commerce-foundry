package com.commercefoundry.domainlayer.product.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class StockAlertPolicyTest {

    @Test
    @DisplayName("configure 는 기준 수량과 판매 속도 opt-in 을 담고 설정 시각은 저장 때 정한다")
    void configureKeepsVelocityFlag() {
        var policy = StockAlertPolicy.configure(1, 3, true);
        assertThat(policy.thresholdQuantity()).isEqualTo(3);
        assertThat(policy.velocityThresholdEnabled()).isTrue();
        assertThat(policy.updatedAt()).isNull();
        assertThatThrownBy(() -> StockAlertPolicy.configure(1, -1, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StockAlertPolicy.configure(0, 1, false)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("opt-in 값이 null 이면 기존 정책 값을 유지하고, 기존 정책이 없으면 꺼짐이다")
    void omittedVelocityFlagKeepsCurrentValue() {
        var optedIn = StockAlertPolicy.configure(1, 2, true);
        var optedOut = StockAlertPolicy.configure(1, 2, false);
        assertThat(StockAlertPolicy.configure(1, 5, null, optedIn).velocityThresholdEnabled()).isTrue();
        assertThat(StockAlertPolicy.configure(1, 5, null, optedIn).thresholdQuantity()).isEqualTo(5);
        assertThat(StockAlertPolicy.configure(1, 5, null, optedOut).velocityThresholdEnabled()).isFalse();
        assertThat(StockAlertPolicy.configure(1, 5, null, null).velocityThresholdEnabled()).isFalse();
    }

    @Test
    @DisplayName("opt-in 값이 오면 기존 값과 무관하게 그 값으로 바꾼다")
    void explicitVelocityFlagReplacesCurrentValue() {
        assertThat(StockAlertPolicy.configure(1, 5, false, StockAlertPolicy.configure(1, 2, true)).velocityThresholdEnabled()).isFalse();
        assertThat(StockAlertPolicy.configure(1, 5, true, StockAlertPolicy.configure(1, 2, false)).velocityThresholdEnabled()).isTrue();
        assertThat(StockAlertPolicy.configure(1, 5, true, null).velocityThresholdEnabled()).isTrue();
    }

    @Test
    @DisplayName("판매 속도 값이 있고 고정 기준보다 클 때만 판매 속도 기준이다")
    void basisIsVelocityOnlyWhenStrictlyLarger() {
        assertThat(StockAlertThresholdBasis.resolve(2, 3L)).isEqualTo(StockAlertThresholdBasis.SALES_VELOCITY);
        assertThat(StockAlertThresholdBasis.resolve(2, 2L)).isEqualTo(StockAlertThresholdBasis.FIXED);
        assertThat(StockAlertThresholdBasis.resolve(2, 1L)).isEqualTo(StockAlertThresholdBasis.FIXED);
        assertThat(StockAlertThresholdBasis.resolve(2, null)).isEqualTo(StockAlertThresholdBasis.FIXED);
        assertThat(StockAlertThresholdBasis.SALES_VELOCITY.toMetadata().name()).isEqualTo("판매 속도 기준");
        assertThat(StockAlertThresholdBasis.FIXED.toMetadata().name()).isEqualTo("고정 기준");
    }
}
