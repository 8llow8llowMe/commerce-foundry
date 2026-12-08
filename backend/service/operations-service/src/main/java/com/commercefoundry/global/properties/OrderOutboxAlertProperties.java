package com.commercefoundry.global.properties;

import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 수집을 켜는 환경이 주문 정책값을 명시한다. 허용 범위는 결제 outbox 수집 계약과 같다. */
@ConfigurationProperties("operations.notifications.order-outbox-alert")
public record OrderOutboxAlertProperties(Duration threshold, Duration suppression, Duration initialDelay, Duration fixedDelay,
                                         Duration maxObservationAge, Duration lockAtMost, NotificationSeverity stalledSeverity) {

    public static final String ENABLED = "operations.notifications.order-outbox-alert.enabled";
    public static final String COLLECTION_ENABLED = "operations.notifications.order-outbox-alert.collection-enabled";

    public OrderOutboxAlertProperties {
        requireDuration("threshold", threshold, Duration.ofDays(1));
        requireDuration("suppression", suppression, Duration.ofDays(7));
        requireDuration("initial-delay", initialDelay, Duration.ofDays(1));
        requireDuration("fixed-delay", fixedDelay, Duration.ofHours(1));
        requireDuration("max-observation-age", maxObservationAge, Duration.ofMinutes(5));
        requireDuration("lock-at-most", lockAtMost, Duration.ofMinutes(10));
        if (stalledSeverity != NotificationSeverity.WARNING && stalledSeverity != NotificationSeverity.CRITICAL) {
            throw new IllegalArgumentException("order-outbox-alert.stalled-severity must be WARNING or CRITICAL");
        }
    }

    private static void requireDuration(String name, Duration value, Duration maximum) {
        if (value == null || value.compareTo(Duration.ofSeconds(1)) < 0 || value.compareTo(maximum) > 0) {
            throw new IllegalArgumentException("Missing or invalid order-outbox-alert." + name);
        }
    }
}
