package com.commercefoundry.domainlayer.notification.adapter.out.client.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.notification.adapter.out.client.feign.RefundRecordingObservationClient;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationErrorCode;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationException;
import com.commercefoundry.domainlayer.notification.application.port.out.query.RefundRecordingObservationQueryResult;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** order 환불 기록 연속 실패 관측 응답 검증 (#727) — 계약 밖 본문 · 전송 실패는 모두 관측 불가(NOTIFICATION_055)이고 원문을 싣지 않는다. */
class RefundRecordingObservationInternalResponseSupportTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final RefundRecordingObservationInternalResponseSupport support =
        new RefundRecordingObservationInternalResponseSupport(CircuitBreakerRegistry.ofDefaults());

    private RefundRecordingObservationQueryResult observe(String json) {
        RefundRecordingObservationClient client = () -> JSON.readTree(json);
        return support.observe(client);
    }

    private static String envelope(String body) {
        return "{\"dataHeader\":{\"success\":true},\"dataBody\":" + body + "}";
    }

    @Test
    void acceptsContractBody() {
        var result = observe(envelope("{\"observedAt\":\"2026-11-30T03:00:00.123456Z\",\"threshold\":3,\"stuckCount\":2,"
            + "\"oldestFirstFailedAt\":\"2026-11-30T02:00:00Z\"}"));

        assertThat(result).isEqualTo(new RefundRecordingObservationQueryResult(Instant.parse("2026-11-30T03:00:00.123456Z"), 3, 2,
            Instant.parse("2026-11-30T02:00:00Z")));
        assertThat(observe(envelope("{\"observedAt\":\"2026-11-30T03:00:00Z\",\"threshold\":3,\"stuckCount\":0,\"oldestFirstFailedAt\":null}"))
            .stuckCount()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"dataHeader\":{\"success\":false},\"dataBody\":null}",
        "BODY:{\"observedAt\":\"2026-11-30T03:00:00Z\",\"threshold\":3,\"stuckCount\":\"1\",\"oldestFirstFailedAt\":\"2026-11-30T02:00:00Z\"}",
        "BODY:{\"observedAt\":\"2026-11-30T03:00:00Z\",\"threshold\":3,\"stuckCount\":1.5,\"oldestFirstFailedAt\":\"2026-11-30T02:00:00Z\"}",
        "BODY:{\"observedAt\":\"2026-11-30T03:00:00Z\",\"threshold\":3,\"stuckCount\":-1,\"oldestFirstFailedAt\":null}",
        "BODY:{\"observedAt\":\"2026-11-30T03:00:00Z\",\"threshold\":1,\"stuckCount\":0,\"oldestFirstFailedAt\":null}",
        "BODY:{\"observedAt\":\"2026-11-30T03:00:00Z\",\"stuckCount\":0,\"oldestFirstFailedAt\":null}",
        "BODY:{\"observedAt\":\"2026-11-30T03:00:00Z\",\"threshold\":3,\"stuckCount\":0}",
        "BODY:{\"observedAt\":\"2026-11-30T03:00:00Z\",\"threshold\":3,\"stuckCount\":0,\"oldestFirstFailedAt\":\"2026-11-30T02:00:00Z\"}",
        "BODY:{\"observedAt\":\"2026-11-30T03:00:00Z\",\"threshold\":3,\"stuckCount\":1,\"oldestFirstFailedAt\":null}",
        "BODY:{\"observedAt\":\"2026-11-30T03:00:00Z\",\"threshold\":3,\"stuckCount\":1,\"oldestFirstFailedAt\":\"2026-11-30T03:00:01Z\"}",
        "BODY:{\"observedAt\":\"2026-11-30T03:00:00.000000001Z\",\"threshold\":3,\"stuckCount\":0,\"oldestFirstFailedAt\":null}",
        "BODY:{\"observedAt\":1764471600,\"threshold\":3,\"stuckCount\":0,\"oldestFirstFailedAt\":null}"
    })
    void rejectsAnythingOutsideContractAsUnavailable(String json) {
        String response = json.startsWith("BODY:") ? envelope(json.substring(5)) : json;
        assertThatThrownBy(() -> observe(response)).isInstanceOfSatisfying(NotificationException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(NotificationErrorCode.REFUND_RECORDING_OBSERVATION_UNAVAILABLE);
            assertThat(exception).hasNoCause();
        });
    }

    @Test
    void transportFailureIsUnavailableWithoutOriginalMessage() {
        RefundRecordingObservationClient client = () -> {
            throw new IllegalStateException("SENTINEL_PRIVATE_URL");
        };
        assertThatThrownBy(() -> support.observe(client)).isInstanceOf(NotificationException.class).hasNoCause()
            .hasMessageNotContaining("SENTINEL_PRIVATE_URL");
    }
}
