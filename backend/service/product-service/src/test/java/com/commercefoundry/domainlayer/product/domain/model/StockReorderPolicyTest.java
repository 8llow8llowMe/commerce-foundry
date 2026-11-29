package com.commercefoundry.domainlayer.product.domain.model;

import static com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy.Uncertainty.INCOMING_POSSIBLY_STALE;
import static com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy.Uncertainty.INCOMING_UNKNOWN;
import static com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy.Uncertainty.LEAD_TIME_DEFAULTED;
import static com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy.Uncertainty.LOW_SAMPLE;
import static com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy.Uncertainty.SHORT_HISTORY;
import static com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy.Uncertainty.STOCKOUT_NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy.LeadTimeSource;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy.Settings;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy.Source;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy.Status;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class StockReorderPolicyTest {

    private static final Instant NOW = Instant.parse("2026-11-29T00:00:00Z");
    private static final Instant OLD_SKU = NOW.minus(Duration.ofDays(400));
    private static final Settings SETTINGS = new Settings(28, null, 7, 14, 5);

    private static Source source(Instant createdAt, long available, long sold, Integer leadTime, Long incoming, boolean restocked) {
        return new Source(1, createdAt, available, sold, 0, 0, leadTime, incoming, restocked);
    }

    @Test
    void reorderNowWhenPositionAtOrBelowReorderPoint() {
        // 28일 56개 = 하루 2개. 납기 14 + 안전 7 → 재주문점 42, 목표 42 + 28 = 70. 가용 30 + 입고 10 = 40 ≤ 42.
        var suggestion = StockReorderPolicy.suggest(source(OLD_SKU, 30, 56, 14, 10L, false), SETTINGS, NOW);

        assertThat(suggestion.status()).isEqualTo(Status.REORDER_NOW);
        assertThat(suggestion.reorderPointQuantity()).isEqualTo(42);
        assertThat(suggestion.recommendedQuantity()).isEqualTo(30);
        assertThat(suggestion.daysOfCover()).isEqualTo(15);
        assertThat(suggestion.effectiveDays()).isEqualTo(28);
        assertThat(suggestion.leadTimeSource()).isEqualTo(LeadTimeSource.SKU);
        assertThat(suggestion.uncertainties()).isEmpty();
    }

    @Test
    void sufficientWhenPositionAboveReorderPointAndRecommendationNeverNegative() {
        var suggestion = StockReorderPolicy.suggest(source(OLD_SKU, 500, 56, 14, 0L, false), SETTINGS, NOW);

        assertThat(suggestion.status()).isEqualTo(Status.SUFFICIENT);
        assertThat(suggestion.recommendedQuantity()).isZero();
    }

    @Test
    void roundsUpPointAndTargetButFloorsDaysOfCover() {
        // 28일 1개: 재주문점 ceil(21/28)=1, 목표 ceil(35/28)=2, 커버 floor(3×28/1)=84.
        var suggestion = StockReorderPolicy.suggest(source(OLD_SKU, 3, 1, 14, 0L, false), SETTINGS, NOW);

        assertThat(suggestion.reorderPointQuantity()).isOne();
        assertThat(suggestion.recommendedQuantity()).isZero();
        assertThat(suggestion.daysOfCover()).isEqualTo(84);
        assertThat(suggestion.uncertainties()).containsExactly(LOW_SAMPLE);
    }

    @Test
    void missingLeadTimeGivesNoQuantityAndDefaultLeadTimeIsFlagged() {
        var missing = StockReorderPolicy.suggest(source(OLD_SKU, 5, 56, null, null, false), SETTINGS, NOW);
        assertThat(missing.status()).isEqualTo(Status.LEAD_TIME_MISSING);
        assertThat(missing.recommendedQuantity()).isNull();
        assertThat(missing.reorderPointQuantity()).isNull();
        assertThat(missing.leadTimeSource()).isEqualTo(LeadTimeSource.NONE);
        assertThat(missing.daysOfCover()).isEqualTo(2);

        var defaulted = StockReorderPolicy.suggest(source(OLD_SKU, 5, 56, null, null, false), new Settings(28, 10, 7, 14, 5), NOW);
        assertThat(defaulted.leadTimeDays()).isEqualTo(10);
        assertThat(defaulted.leadTimeSource()).isEqualTo(LeadTimeSource.DEFAULT);
        assertThat(defaulted.uncertainties()).containsExactlyInAnyOrder(LEAD_TIME_DEFAULTED, INCOMING_UNKNOWN);
    }

    @Test
    void noSalesIsNoRecentSalesWithZeroOrNullRecommendation() {
        var withLeadTime = StockReorderPolicy.suggest(source(OLD_SKU, 5, 0, 14, 0L, false), SETTINGS, NOW);
        assertThat(withLeadTime.status()).isEqualTo(Status.NO_RECENT_SALES);
        assertThat(withLeadTime.recommendedQuantity()).isZero();
        assertThat(withLeadTime.daysOfCover()).isNull();

        var withoutLeadTime = StockReorderPolicy.suggest(source(OLD_SKU, 5, 0, null, 0L, false), SETTINGS, NOW);
        assertThat(withoutLeadTime.status()).isEqualTo(Status.NO_RECENT_SALES);
        assertThat(withoutLeadTime.recommendedQuantity()).isNull();
    }

    @Test
    void youngSkuUsesItsAgeAndFlagsShortHistoryStockoutAndStaleIncoming() {
        // 생성 7일 SKU 가 14개 판매 = 하루 2개(28일로 나누면 0.5개로 과소). 가용 0.
        var suggestion = StockReorderPolicy.suggest(source(NOW.minus(Duration.ofDays(7)), 0, 14, 14, 3L, true), SETTINGS, NOW);

        assertThat(suggestion.effectiveDays()).isEqualTo(7);
        assertThat(suggestion.reorderPointQuantity()).isEqualTo(42);
        assertThat(suggestion.recommendedQuantity()).isEqualTo(67);
        assertThat(suggestion.uncertainties()).containsExactlyInAnyOrder(SHORT_HISTORY, STOCKOUT_NOW, INCOMING_POSSIBLY_STALE);

        var sameDay = StockReorderPolicy.suggest(source(NOW.minusSeconds(60), 0, 1, 14, 0L, false), SETTINGS, NOW);
        assertThat(sameDay.effectiveDays()).as("생성 당일도 0으로 나누지 않는다").isOne();
    }

    @Test
    void settingsRejectOutOfRangeValues() {
        assertThatThrownBy(() -> new Settings(13, null, 7, 14, 5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Settings(366, null, 7, 14, 5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Settings(28, 0, 7, 14, 5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Settings(28, null, -1, 14, 5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Settings(28, null, 7, 0, 5)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new Settings(14, 365, 0, 1, 0).salesWindowDays()).isEqualTo(14);
    }
}
