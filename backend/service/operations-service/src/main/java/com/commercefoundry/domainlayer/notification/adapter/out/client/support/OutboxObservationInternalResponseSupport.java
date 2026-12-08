package com.commercefoundry.domainlayer.notification.adapter.out.client.support;

import com.commercefoundry.domainlayer.notification.application.exception.NotificationErrorCode;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationException;
import com.commercefoundry.domainlayer.notification.application.port.out.query.OutboxObservationQueryResult;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Instant;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
@RequiredArgsConstructor
public class OutboxObservationInternalResponseSupport {
    private final CircuitBreakerRegistry registry;

    public OutboxObservationQueryResult observe(String circuit, NotificationErrorCode unavailable, Supplier<JsonNode> read) {
        try {
            return registry.circuitBreaker(circuit).executeSupplier(() -> normalize(read.get()));
        } catch (RuntimeException ignored) {
            throw new NotificationException(unavailable);
        }
    }
    private OutboxObservationQueryResult normalize(JsonNode root) {
        if (root == null || !root.path("dataHeader").path("success").isBoolean() || !root.path("dataHeader").path("success").booleanValue()) {
            throw new IllegalArgumentException("Invalid observation envelope");
        }
        var body = root.path("dataBody");
        var count = body.path("readyUnpublishedCount");
        var oldest = body.path("oldestReadyAvailableAt");
        if (!count.isIntegralNumber() || !count.canConvertToLong() || oldest.isMissingNode()) {
            throw new IllegalArgumentException("Invalid observation body");
        }
        return new OutboxObservationQueryResult(instant(body.path("observedAt")), count.longValue(), oldest.isNull() ? null : instant(oldest));
    }
    private Instant instant(JsonNode node) {
        if (!node.isString()) {
            throw new IllegalArgumentException("Invalid timestamp");
        }
        var instant = Instant.parse(node.stringValue());
        if (instant.getNano() % 1000 != 0) {
            throw new IllegalArgumentException("Invalid timestamp precision");
        }
        return instant;
    }
}
