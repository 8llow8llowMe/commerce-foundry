package com.commercefoundry.global.properties;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 상담원 이관 알림 (#471-B2).
 *
 * @param enabled             기본 꺼짐. 메시징({@code commerce.messaging.enabled})과 둘 다 켜야 리스너가 뜬다
 * @param suppressionWindow   같은 대화에서 이 시간 안에 이미 알렸으면 새 이관 회차도 알림 없이 기록만 한다(기본 10분, 0 초과 · 1일 이하)
 */
@ConfigurationProperties("operations.notifications.cs-handoff-alert")
public record CsHandoffAlertProperties(boolean enabled, Duration suppressionWindow) {
    public CsHandoffAlertProperties {
        if (suppressionWindow == null) {
            suppressionWindow = Duration.ofMinutes(10);
        }
        if (suppressionWindow.isNegative() || suppressionWindow.isZero() || suppressionWindow.compareTo(Duration.ofDays(1)) > 0) {
            throw new IllegalArgumentException("CS handoff alert suppression window must be positive and at most 1 day");
        }
    }
}
