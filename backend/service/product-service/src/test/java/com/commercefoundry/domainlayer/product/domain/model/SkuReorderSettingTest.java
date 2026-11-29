package com.commercefoundry.domainlayer.product.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class SkuReorderSettingTest {

    private static final Instant BEFORE = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant NOW = Instant.parse("2026-11-29T00:00:00Z");

    @Test
    void firstIncomingQuantityStampsNowAndLeadTimeOnlyLeavesStampEmpty() {
        var withIncoming = SkuReorderSetting.configure(1, null, 30L, null, NOW);
        assertThat(withIncoming.incomingUpdatedAt()).isEqualTo(NOW);
        assertThat(withIncoming.leadTimeDays()).isNull();

        var leadTimeOnly = SkuReorderSetting.configure(1, 14, null, null, NOW);
        assertThat(leadTimeOnly.incomingQuantity()).isNull();
        assertThat(leadTimeOnly.incomingUpdatedAt()).isNull();
    }

    @Test
    void sameIncomingQuantityKeepsStampWhileChangedOrClearedQuantityDoesNot() {
        var previous = new SkuReorderSetting(1, 14, 30L, BEFORE, BEFORE);

        assertThat(SkuReorderSetting.configure(1, 21, 30L, previous, NOW).incomingUpdatedAt()).as("납기만 바꾸면 입고 예정 시각은 그대로").isEqualTo(BEFORE);
        assertThat(SkuReorderSetting.configure(1, 14, 31L, previous, NOW).incomingUpdatedAt()).isEqualTo(NOW);
        assertThat(SkuReorderSetting.configure(1, 14, 0L, previous, NOW).incomingUpdatedAt()).isEqualTo(NOW);
        assertThat(SkuReorderSetting.configure(1, 14, null, previous, NOW).incomingUpdatedAt()).isNull();
    }

    @Test
    void rejectsOutOfRangeValuesAndEmptySetting() {
        assertThat(SkuReorderSetting.isEmpty(null, null)).isTrue();
        assertThat(SkuReorderSetting.isEmpty(1, null)).isFalse();
        assertThat(SkuReorderSetting.configure(1, 1, null, null, NOW).leadTimeDays()).isOne();
        assertThat(SkuReorderSetting.configure(1, 365, null, null, NOW).leadTimeDays()).isEqualTo(365);
        assertThatThrownBy(() -> SkuReorderSetting.configure(1, 0, null, null, NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SkuReorderSetting.configure(1, 366, null, null, NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SkuReorderSetting.configure(1, null, -1L, null, NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SkuReorderSetting.configure(1, null, null, null, NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SkuReorderSetting.configure(0, 14, null, null, NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SkuReorderSetting(1, null, 5L, null, null)).as("수량과 변경 시각은 함께 있어야 한다")
            .isInstanceOf(IllegalArgumentException.class);
    }
}
