package com.commercefoundry.global.properties;

import com.commercefoundry.domainlayer.order.domain.model.ReturnReapplyGrace;
import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 자동 구매 확정 설정 · 조회.
 *
 * @param returnReapplyGrace 반품 정리(거절 · 일부 환불)로 배송 완료에 돌아온 뒤 자동 확정을 미루는 기간 N (#722, 1d~90d)
 * @param returnReapplyCapExtension 기본 기간 P 위에 더하는 배송 완료 기준 절대 상한 폭 — 상한 M = P + 이 값 (#722, 1d~90d)
 */
@ConfigurationProperties("order.purchase-confirmation.auto")
public record OrderAutoConfirmationProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("7d") Duration period,
    @DefaultValue("1h") Duration interval,
    @DefaultValue("100") int batchSize,
    @DefaultValue("10") int maxBatchesPerRun,
    @DefaultValue("7d") Duration returnReapplyGrace,
    @DefaultValue("30d") Duration returnReapplyCapExtension
) {
    private static final Duration MIN_REAPPLY = Duration.ofDays(1);
    private static final Duration MAX_REAPPLY = Duration.ofDays(90);

    public OrderAutoConfirmationProperties {
        Objects.requireNonNull(period, "period");
        Objects.requireNonNull(interval, "interval");
        Objects.requireNonNull(returnReapplyGrace, "returnReapplyGrace");
        Objects.requireNonNull(returnReapplyCapExtension, "returnReapplyCapExtension");
        if (period.compareTo(Duration.ofDays(1)) < 0 || period.compareTo(Duration.ofDays(30)) > 0) {
            throw new IllegalArgumentException("order.purchase-confirmation.auto.period must be 1d~30d: " + period);
        }
        if (interval.compareTo(Duration.ofMillis(1)) < 0 || interval.compareTo(Duration.ofMillis(Long.MAX_VALUE)) > 0) {
            throw new IllegalArgumentException("order.purchase-confirmation.auto.interval must be positive milliseconds: " + interval);
        }
        if (batchSize < 1 || batchSize > 100 || maxBatchesPerRun < 1 || maxBatchesPerRun > 10) {
            throw new IllegalArgumentException("order.purchase-confirmation.auto batch-size must be 1~100 and max-batches-per-run 1~10");
        }
        if (returnReapplyGrace.compareTo(MIN_REAPPLY) < 0 || returnReapplyGrace.compareTo(MAX_REAPPLY) > 0) {
            throw new IllegalArgumentException("order.purchase-confirmation.auto.return-reapply-grace must be 1d~90d: " + returnReapplyGrace);
        }
        if (returnReapplyCapExtension.compareTo(MIN_REAPPLY) < 0 || returnReapplyCapExtension.compareTo(MAX_REAPPLY) > 0) {
            throw new IllegalArgumentException("order.purchase-confirmation.auto.return-reapply-cap-extension must be 1d~90d: " + returnReapplyCapExtension);
        }
    }

    /**
     * 반품 정리 뒤 자동 구매 확정 기한의 산식 값 (#722) — P = {@link #period()}, N = {@link #returnReapplyGrace()}, M = P + {@link #returnReapplyCapExtension()}.
     * 반품 정리 네 경로(거절 · 자동 환불 반영 · 수동 환불 확정 · 어드민 주문 정리 #695 PR-4)가 같은 값을 쓴다.
     */
    public ReturnReapplyGrace reapplyGrace() {
        return new ReturnReapplyGrace(period, returnReapplyGrace, period.plus(returnReapplyCapExtension));
    }
}
