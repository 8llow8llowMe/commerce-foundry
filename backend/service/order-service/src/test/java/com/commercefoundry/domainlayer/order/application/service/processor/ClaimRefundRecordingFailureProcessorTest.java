package com.commercefoundry.domainlayer.order.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.order.application.info.ClaimRefundRecordingObservationInfo;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRefundRecordingFailurePort;
import com.commercefoundry.domainlayer.order.application.port.out.query.ClaimRefundRecordingObservationQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.global.properties.ClaimRefundRecordingAlertProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** 환불 기록 연속 실패 관측 (#727) — 기준에 닿은 그 한 번만 경보하고, 일시 실패 한 번 · 기준을 넘어선 반복은 경보하지 않는다. 값은 모두 가짜다. */
@ExtendWith(OutputCaptureExtension.class)
class ClaimRefundRecordingFailureProcessorTest {

    private static final Instant NOW = Instant.parse("2026-11-29T01:00:00.123456789Z");
    private static final String ALERT = "claim refund recording keeps failing, operator check needed";

    private final ClaimRefundRecordingFailurePort port = mock(ClaimRefundRecordingFailurePort.class);
    private final ClaimRefundRecordingFailureProcessor processor = new ClaimRefundRecordingFailureProcessor(port,
        new ClaimRefundRecordingAlertProperties(3), Clock.fixed(NOW, ZoneOffset.UTC));

    private static Claim claim() {
        Claim claim = mock(Claim.class);
        when(claim.id()).thenReturn(77L);
        when(claim.type()).thenReturn(Claim.Type.CANCELLATION);
        return claim;
    }

    @Test
    @DisplayName("잠금 경합 같은 일시 실패 한 번(연속 1)은 경보하지 않는다")
    void singleTransientFailureDoesNotAlert(CapturedOutput output) {
        when(port.recordFailure(77L, NOW)).thenReturn(1);

        assertThat(processor.recordUnavailable(claim())).isEqualTo(1);

        assertThat(output).doesNotContain(ALERT);
    }

    @Test
    @DisplayName("연속 3 회째에 클레임 아이디 · 유형 · 횟수만 실은 ERROR 경보를 한 번 남기고, 4 회째부터는 다시 남기지 않는다")
    void alertsOnceWhenReachingThreshold(CapturedOutput output) {
        Claim claim = claim();
        when(port.recordFailure(eq(77L), eq(NOW))).thenReturn(2, 3, 4, 5);

        processor.recordUnavailable(claim);
        assertThat(output).doesNotContain(ALERT);
        processor.recordUnavailable(claim);
        processor.recordUnavailable(claim);
        processor.recordUnavailable(claim);

        assertThat(output.getOut().split(ALERT, -1)).hasSize(2);
        assertThat(output).contains("ERROR").contains("claimId=77, type=CANCELLATION, consecutive=3");
    }

    @Test
    @DisplayName("끊김은 그 클레임 행을 지운다")
    void clearDelegates() {
        processor.clear(77L);

        verify(port).clear(77L);
    }

    @Test
    @DisplayName("관측은 마이크로초로 자른 같은 시각과 설정 기준을 쿼리 · 응답에 함께 쓴다")
    void observeUsesOneMicrosecondCutoff() {
        Instant cutoff = Instant.parse("2026-11-29T01:00:00.123456Z");
        when(port.observe(3, cutoff)).thenReturn(new ClaimRefundRecordingObservationQueryResult(2, cutoff.minusSeconds(600)));

        assertThat(processor.observe()).isEqualTo(new ClaimRefundRecordingObservationInfo(cutoff, 3, 2, cutoff.minusSeconds(600)));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 101})
    @DisplayName("기준은 2~100 이다 — 1 이면 잠금 경합 한 번에도 울린다")
    void thresholdRange(int threshold) {
        assertThatThrownBy(() -> new ClaimRefundRecordingAlertProperties(threshold)).isInstanceOf(IllegalArgumentException.class);
    }
}
