package com.commercefoundry.global.properties;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("order.cart-abandonment-scan")
public record CartAbandonmentScanProperties(
    Instant eligibleFrom,
    @DefaultValue("24h") Duration idleFor,
    @DefaultValue("1m") Duration interval,
    @DefaultValue("50") int pageSize
) {
    public CartAbandonmentScanProperties {
        if (eligibleFrom == null || !eligibleFrom.equals(eligibleFrom.truncatedTo(ChronoUnit.MICROS))) {
            throw new IllegalArgumentException("cart abandonment eligible-from must be explicit and have microsecond precision");
        }
        if (idleFor == null || !idleFor.isPositive() || interval == null || interval.compareTo(Duration.ofSeconds(1)) < 0) {
            throw new IllegalArgumentException("cart abandonment idle-for must be positive and interval at least one second");
        }
        if (pageSize < 1 || pageSize > 100) {
            throw new IllegalArgumentException("cart abandonment page-size must be in [1,100]");
        }
    }
}
