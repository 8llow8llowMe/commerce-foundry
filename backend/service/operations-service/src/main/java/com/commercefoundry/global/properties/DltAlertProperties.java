package com.commercefoundry.global.properties;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param memberWithdrawnEnabled 회원 탈퇴 정리 실패({@code auth.member-withdrawn.dlt})도 받는다 (#1931). 켠 환경에서만 그 토픽을 구독하고 기동 때 확인한다
 */
@ConfigurationProperties("operations.notifications.dlt-alert")
public record DltAlertProperties(boolean enabled, Duration suppression, boolean memberWithdrawnEnabled) {
    public DltAlertProperties {
        if (suppression == null) {
            suppression = Duration.ofHours(1);
        }
        if (suppression.isNegative() || suppression.isZero() || suppression.compareTo(Duration.ofDays(7)) > 0) {
            throw new IllegalArgumentException("DLT suppression must be positive and at most 7 days");
        }
    }
}
