package com.commercefoundry.domainlayer.notification.adapter.out.client.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.notification.adapter.out.client.feign.PaymentRestorationObservationClient;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationErrorCode;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationException;
import com.commercefoundry.domainlayer.notification.application.port.out.query.PaymentRestorationObservationQueryResult;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** order 관측 응답 검증 (#808) — 계약 밖 본문 · 전송 실패는 모두 관측 불가(NOTIFICATION_054)이고 원문을 싣지 않는다. */
class PaymentRestorationObservationInternalResponseSupportTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final PaymentRestorationObservationInternalResponseSupport support =
        new PaymentRestorationObservationInternalResponseSupport(CircuitBreakerRegistry.ofDefaults());

    private PaymentRestorationObservationQueryResult observe(String json) {
        PaymentRestorationObservationClient client = () -> JSON.readTree(json);
        return support.observe(client);
    }

    private static String envelope(String body) {
        return "{\"dataHeader\":{\"success\":true},\"dataBody\":" + body + "}";
    }

    @Test
    void acceptsContractBody() {
        var result = observe(envelope("{\"observedAt\":\"2026-11-29T03:00:00.123456Z\",\"pendingCount\":3,"
            + "\"oldestPendingCreatedAt\":\"2026-11-29T02:00:00Z\",\"heldCount\":0,\"oldestHeldCreatedAt\":null}"));

        assertThat(result).isEqualTo(new PaymentRestorationObservationQueryResult(Instant.parse("2026-11-29T03:00:00.123456Z"), 3,
            Instant.parse("2026-11-29T02:00:00Z"), 0, null));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"dataHeader\":{\"success\":false},\"dataBody\":null}",
        "BODY:{\"observedAt\":\"2026-11-29T03:00:00Z\",\"pendingCount\":\"3\",\"oldestPendingCreatedAt\":\"2026-11-29T02:00:00Z\",\"heldCount\":0,\"oldestHeldCreatedAt\":null}",
        "BODY:{\"observedAt\":\"2026-11-29T03:00:00Z\",\"pendingCount\":1.5,\"oldestPendingCreatedAt\":\"2026-11-29T02:00:00Z\",\"heldCount\":0,\"oldestHeldCreatedAt\":null}",
        "BODY:{\"observedAt\":\"2026-11-29T03:00:00Z\",\"pendingCount\":null,\"oldestPendingCreatedAt\":null,\"heldCount\":0,\"oldestHeldCreatedAt\":null}",
        "BODY:{\"observedAt\":\"2026-11-29T03:00:00Z\",\"pendingCount\":-1,\"oldestPendingCreatedAt\":null,\"heldCount\":0,\"oldestHeldCreatedAt\":null}",
        "BODY:{\"observedAt\":\"2026-11-29T03:00:00Z\",\"pendingCount\":0,\"heldCount\":0,\"oldestHeldCreatedAt\":null}",
        "BODY:{\"observedAt\":\"2026-11-29T03:00:00Z\",\"pendingCount\":0,\"oldestPendingCreatedAt\":\"2026-11-29T02:00:00Z\",\"heldCount\":0,\"oldestHeldCreatedAt\":null}",
        "BODY:{\"observedAt\":\"2026-11-29T03:00:00Z\",\"pendingCount\":0,\"oldestPendingCreatedAt\":null,\"heldCount\":1,\"oldestHeldCreatedAt\":\"2026-11-29T03:00:01Z\"}",
        "BODY:{\"observedAt\":\"2026-11-29T03:00:00.000000001Z\",\"pendingCount\":0,\"oldestPendingCreatedAt\":null,\"heldCount\":0,\"oldestHeldCreatedAt\":null}",
        "BODY:{\"observedAt\":1764385200,\"pendingCount\":0,\"oldestPendingCreatedAt\":null,\"heldCount\":0,\"oldestHeldCreatedAt\":null}",
        "BODY:{\"observedAt\":\"2026-11-29T03:00:00Z\",\"pendingCount\":99999999999999999999,\"oldestPendingCreatedAt\":\"2026-11-29T02:00:00Z\",\"heldCount\":0,\"oldestHeldCreatedAt\":null}"
    })
    void rejectsAnythingOutsideContractAsUnavailable(String json) {
        String response = json.startsWith("BODY:") ? envelope(json.substring(5)) : json;
        assertThatThrownBy(() -> observe(response)).isInstanceOfSatisfying(NotificationException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(NotificationErrorCode.PAYMENT_RESTORATION_OBSERVATION_UNAVAILABLE);
            assertThat(exception).hasNoCause();
        });
    }

    @Test
    void transportFailureIsUnavailableWithoutOriginalMessage() {
        PaymentRestorationObservationClient client = () -> {
            throw new IllegalStateException("SENTINEL_PRIVATE_URL");
        };
        assertThatThrownBy(() -> support.observe(client)).isInstanceOf(NotificationException.class).hasNoCause()
            .hasMessageNotContaining("SENTINEL_PRIVATE_URL");
    }
}
