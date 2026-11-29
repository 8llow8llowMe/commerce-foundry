package com.commercefoundry.global.properties;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 결제 반영 재고 복원 이상 알림 (#808, {@code anomaly-notifications.md}). 기본 OFF.
 *
 * @param agingThreshold 가장 오래된 복원 대기가 이만큼 지나면 "복원 장기 대기" 사고다(order {@code backlog-warn-age} 와 같은 30분)
 * @param suppression 같은 사고가 이어질 때 반복 알림 간격
 * @param maxObservationAge 원천 관측 시각이 이보다 오래되면 받지 않는다
 * @param lockAtMost 수집 락 lease
 */
@ConfigurationProperties("operations.notifications.payment-restoration-alert")
public record PaymentRestorationAlertProperties(boolean enabled, Duration agingThreshold, Duration suppression, Duration initialDelay,
                                               Duration fixedDelay, Duration maxObservationAge, Duration lockAtMost) {
    public PaymentRestorationAlertProperties {
        agingThreshold = bounded(agingThreshold, Duration.ofMinutes(30), Duration.ofDays(1));
        suppression = bounded(suppression, Duration.ofHours(1), Duration.ofDays(7));
        initialDelay = bounded(initialDelay, Duration.ofMinutes(1), Duration.ofDays(1));
        fixedDelay = bounded(fixedDelay, Duration.ofMinutes(1), Duration.ofHours(1));
        maxObservationAge = bounded(maxObservationAge, Duration.ofSeconds(30), Duration.ofMinutes(5));
        lockAtMost = bounded(lockAtMost, Duration.ofMinutes(2), Duration.ofMinutes(10));
    }

    private static Duration bounded(Duration value, Duration fallback, Duration maximum) {
        value = value == null ? fallback : value;
        if (value.compareTo(Duration.ofSeconds(1)) < 0 || value.compareTo(maximum) > 0) {
            throw new IllegalArgumentException("Invalid payment restoration alert duration");
        }
        return value;
    }
}
