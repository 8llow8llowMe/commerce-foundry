package com.commercefoundry.global.properties;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 판매 속도 기반 품절 임박 기준(#229 B안). 기본값은 {@code application.yml} 에 두고 값이 빠지거나 범위를 벗어나면 기동하지 않는다.
 * 판매 기간 · 안전 일수 · 기본 납기는 재주문 추천 설정({@code stock.reorder.*})을 그대로 쓴다 — 속도 값은 그 스냅숏의 재주문 시점 수량이다.
 *
 * @param maxSnapshotAge 재주문 추천 스냅숏 계산 시각이 지금부터 이 시간 안일 때만 판매 속도 기준을 쓴다. 넘으면 모든 SKU 가 고정 기준만 쓴다. 1분~7일
 */
@ConfigurationProperties(prefix = "stock.alert.velocity-threshold")
public record StockAlertVelocityThresholdProperties(Duration maxSnapshotAge) {

    public static final Duration MIN_SNAPSHOT_AGE = Duration.ofMinutes(1);
    public static final Duration MAX_SNAPSHOT_AGE = Duration.ofDays(7);

    public StockAlertVelocityThresholdProperties {
        Objects.requireNonNull(maxSnapshotAge, "stock.alert.velocity-threshold.max-snapshot-age 설정이 없습니다.");
        if (maxSnapshotAge.compareTo(MIN_SNAPSHOT_AGE) < 0 || maxSnapshotAge.compareTo(MAX_SNAPSHOT_AGE) > 0) {
            throw new IllegalArgumentException("stock.alert.velocity-threshold.max-snapshot-age 는 1분 이상 7일 이하여야 합니다: " + maxSnapshotAge);
        }
    }

    /** 재주문 추천 재계산 간격({@code stock.reorder.fixed-delay})보다 길어야 한다. 같거나 짧으면 정상 주기에서도 기준이 흔들린다. */
    public void requireLongerThan(Duration reorderFixedDelay) {
        Objects.requireNonNull(reorderFixedDelay, "stock.reorder.fixed-delay");
        if (maxSnapshotAge.compareTo(reorderFixedDelay) <= 0) {
            throw new IllegalArgumentException("stock.alert.velocity-threshold.max-snapshot-age 는 stock.reorder.fixed-delay 보다 길어야 합니다: "
                + maxSnapshotAge + " <= " + reorderFixedDelay);
        }
    }
}
