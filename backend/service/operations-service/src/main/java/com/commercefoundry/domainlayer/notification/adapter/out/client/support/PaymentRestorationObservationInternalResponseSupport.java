package com.commercefoundry.domainlayer.notification.adapter.out.client.support;

import com.commercefoundry.domainlayer.notification.adapter.out.client.feign.PaymentRestorationObservationClient;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationErrorCode;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationException;
import com.commercefoundry.domainlayer.notification.application.port.out.query.PaymentRestorationObservationQueryResult;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * order 관측 응답 검증 (#808) — 성공 봉투, 정수 long 건수, ISO Instant 문자열(마이크로초 이하), 0 건이면 null · 양수면 관측 시각 이하.
 * 그 밖(전송 실패 · 서킷 · 비정상 본문)은 모두 {@code NOTIFICATION_054} 다. 원문 응답 · 예외는 싣지 않는다.
 */
@Component
@RequiredArgsConstructor
public class PaymentRestorationObservationInternalResponseSupport {
    private final CircuitBreakerRegistry registry;

    public PaymentRestorationObservationQueryResult observe(PaymentRestorationObservationClient client) {
        try {
            return registry.circuitBreaker("order-service").executeSupplier(() -> normalize(client.observation()));
        } catch (RuntimeException ignored) {
            throw new NotificationException(NotificationErrorCode.PAYMENT_RESTORATION_OBSERVATION_UNAVAILABLE);
        }
    }

    private PaymentRestorationObservationQueryResult normalize(JsonNode root) {
        if (root == null || !root.path("dataHeader").path("success").isBoolean() || !root.path("dataHeader").path("success").booleanValue()) {
            throw new IllegalArgumentException("Invalid observation envelope");
        }
        var body = root.path("dataBody");
        return new PaymentRestorationObservationQueryResult(instant(body.path("observedAt")), count(body.path("pendingCount")),
            nullableInstant(body.path("oldestPendingCreatedAt")), count(body.path("heldCount")), nullableInstant(body.path("oldestHeldCreatedAt")));
    }

    private static long count(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            throw new IllegalArgumentException("Invalid observation count");
        }
        return node.longValue();
    }

    private static Instant nullableInstant(JsonNode node) {
        if (node.isMissingNode()) {
            throw new IllegalArgumentException("Missing observation timestamp");
        }
        return node.isNull() ? null : instant(node);
    }

    private static Instant instant(JsonNode node) {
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
