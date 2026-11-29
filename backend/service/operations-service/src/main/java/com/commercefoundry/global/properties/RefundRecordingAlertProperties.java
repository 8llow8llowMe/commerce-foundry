package com.commercefoundry.global.properties;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 환불 기록 연속 실패 이상 알림 (#727, {@code anomaly-notifications.md}). 기본 OFF. 연속 실패 기준(횟수)은 order 가 정하고 관측에 싣는다 —
 * 여기서는 멈춘 클레임이 1건이라도 있으면 사고다.
 *
 * @param suppression 같은 사고가 이어질 때 반복 알림 간격
 * @param maxObservationAge 원천 관측 시각이 이보다 오래되면 받지 않는다
 * @param lockAtMost 수집 락 lease
 */
@ConfigurationProperties("operations.notifications.refund-recording-alert")
public record RefundRecordingAlertProperties(boolean enabled, Duration suppression, Duration initialDelay, Duration fixedDelay,
                                             Duration maxObservationAge, Duration lockAtMost) {

    public RefundRecordingAlertProperties {
        suppression = bounded(suppression, Duration.ofHours(1), Duration.ofDays(7));
        initialDelay = bounded(initialDelay, Duration.ofMinutes(1), Duration.ofDays(1));
        fixedDelay = bounded(fixedDelay, Duration.ofMinutes(1), Duration.ofHours(1));
        maxObservationAge = bounded(maxObservationAge, Duration.ofSeconds(30), Duration.ofMinutes(5));
        lockAtMost = bounded(lockAtMost, Duration.ofMinutes(2), Duration.ofMinutes(10));
    }

    private static Duration bounded(Duration value, Duration fallback, Duration maximum) {
        value = value == null ? fallback : value;
        if (value.compareTo(Duration.ofSeconds(1)) < 0 || value.compareTo(maximum) > 0) {
            throw new IllegalArgumentException("Invalid refund recording alert duration");
        }
        return value;
    }
}
