package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.operationsassistant.application.port.out.PaymentApprovalOutcomeSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentApprovalOutcomes;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 결제 승인 결과 집계 원천 조회 (#224) — 원천 계약 밖 요청(범위 · 정밀도 · 24시간 · 미래 컷오프)은 payment 를 부르기 전에 막는다. */
class PaymentApprovalOutcomeSourceProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    private static final Instant CUTOFF = NOW.minus(Duration.ofMinutes(1));
    private static final Instant FROM = CUTOFF.minus(Duration.ofHours(24));

    private final PaymentApprovalOutcomeSourcePort port = mock(PaymentApprovalOutcomeSourcePort.class);
    private final PaymentApprovalOutcomeSourceProcessor processor = new PaymentApprovalOutcomeSourceProcessor(port, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void aRequestInsideTheContractIsForwardedUnchanged() {
        var outcomes = new PaymentApprovalOutcomes(List.of());
        when(port.readOutcomes(FROM, CUTOFF)).thenReturn(outcomes);
        when(port.readOutcomes(CUTOFF, NOW)).thenReturn(outcomes);

        // 정확히 24시간인 창과, 정확히 지금인 컷오프를 받는다.
        assertThat(processor.readOutcomes(FROM, CUTOFF)).isSameAs(outcomes);
        assertThat(processor.readOutcomes(CUTOFF, NOW)).isSameAs(outcomes);
    }

    @Test
    void requestsOutsideTheContractNeverReachPayment() {
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readOutcomes(null, CUTOFF));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readOutcomes(FROM, null));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readOutcomes(CUTOFF, CUTOFF));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readOutcomes(FROM.minusNanos(1_000), CUTOFF));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readOutcomes(FROM.plusNanos(1), CUTOFF));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readOutcomes(Instant.EPOCH.minusSeconds(1), Instant.EPOCH.plusSeconds(1)));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readOutcomes(CUTOFF, NOW.plusNanos(1_000)));
        verifyNoInteractions(port);
    }
}
