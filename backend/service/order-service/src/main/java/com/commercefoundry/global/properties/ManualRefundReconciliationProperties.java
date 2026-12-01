package com.commercefoundry.global.properties;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("order.manual-refund-reconciliation")
public record ManualRefundReconciliationProperties(@DefaultValue("1m") Duration interval, @DefaultValue("1m") Duration grace) {

    public ManualRefundReconciliationProperties {
        if (interval.compareTo(Duration.ofSeconds(1)) < 0 || grace.isZero() || grace.isNegative()) {
            throw new IllegalArgumentException("manual refund reconciliation requires at least a one second interval and positive grace");
        }
    }
}
