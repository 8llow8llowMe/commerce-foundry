package com.commercefoundry.domainlayer.order.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.ClaimRefundRecordingObservationInternalPresenter;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRefundRecordingFailurePort;
import com.commercefoundry.domainlayer.order.application.port.out.query.ClaimRefundRecordingObservationQueryResult;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimRefundRecordingFailureProcessor;
import com.commercefoundry.global.properties.ClaimRefundRecordingAlertProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;

/** 환불 기록 연속 실패 관측 (#727) — 응답은 마이크로초 기준 시각 · 기준 · 건수 · 시각이고, DB · 트랜잭션 실패는 원인 없는 503 ORDER_061 이다. */
class ClaimRefundRecordingObservationInternalFacadeTest {

    private static final Instant NOW = Instant.parse("2026-11-29T01:00:00.123456789Z");
    private final ClaimRefundRecordingFailurePort port = mock(ClaimRefundRecordingFailurePort.class);
    private final ClaimRefundRecordingObservationInternalFacade facade = new ClaimRefundRecordingObservationInternalFacade(
        new ClaimRefundRecordingFailureProcessor(port, new ClaimRefundRecordingAlertProperties(3), Clock.fixed(NOW, ZoneOffset.UTC)),
        new ClaimRefundRecordingObservationInternalPresenter());

    @Test
    void usesOneMicrosecondCutoffForQueryAndResponse() {
        Instant cutoff = Instant.parse("2026-11-29T01:00:00.123456Z");
        when(port.observe(3, cutoff)).thenReturn(new ClaimRefundRecordingObservationQueryResult(2, cutoff.minusSeconds(600)));

        var response = facade.observe();

        assertThat(response.observedAt()).isEqualTo(cutoff);
        assertThat(response.threshold()).isEqualTo(3);
        assertThat(response.stuckCount()).isEqualTo(2);
        assertThat(response.oldestFirstFailedAt()).isEqualTo(cutoff.minusSeconds(600));
    }

    @Test
    void dataAccessOrTransactionFailureBecomesUnavailableWithoutCause() {
        doThrow(new DataAccessResourceFailureException("PRIVATE db detail")).when(port).observe(anyInt(), any());
        assertThatThrownBy(facade::observe).isInstanceOfSatisfying(OrderException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.CLAIM_REFUND_RECORDING_OBSERVATION_UNAVAILABLE);
            assertThat(exception).hasNoCause().hasMessageNotContaining("PRIVATE");
        });

        doThrow(new CannotCreateTransactionException("PRIVATE tx detail")).when(port).observe(anyInt(), any());
        assertThatThrownBy(facade::observe).isInstanceOfSatisfying(OrderException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.CLAIM_REFUND_RECORDING_OBSERVATION_UNAVAILABLE);
            assertThat(exception).hasNoCause().hasMessageNotContaining("PRIVATE");
        });
    }
}
