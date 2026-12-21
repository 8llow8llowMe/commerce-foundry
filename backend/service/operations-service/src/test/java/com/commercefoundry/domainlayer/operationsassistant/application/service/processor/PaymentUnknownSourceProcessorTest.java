package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.operationsassistant.application.port.out.PaymentUnknownSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Cursor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidatePage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 결과 미확정 결제 원천 조회 (#224 P3-1 PR-C) — 원천 계약 밖 요청(범위 · 정밀도 · 366일 · 상한 · 미래 컷오프)은 payment 를 부르기 전에 막는다. */
class PaymentUnknownSourceProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    private static final Instant CUTOFF = NOW.minus(Duration.ofMinutes(1));
    private static final Instant FROM = CUTOFF.minus(Duration.ofDays(366));

    private final PaymentUnknownSourcePort port = mock(PaymentUnknownSourcePort.class);
    private final PaymentUnknownSourceProcessor processor = new PaymentUnknownSourceProcessor(port, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void aRequestInsideTheContractIsForwardedUnchanged() {
        var page = new PaymentUnknownCandidatePage(List.of(), false);
        var after = new Cursor(FROM, Long.MAX_VALUE);
        when(port.readCandidates(CUTOFF, NOW, 1, null)).thenReturn(page);
        when(port.readCandidates(FROM, CUTOFF, 50, null)).thenReturn(page);
        when(port.readCandidates(FROM, CUTOFF, 50, after)).thenReturn(page);

        // 366일 창 그대로 받는다.
        assertThat(processor.readCandidates(FROM, CUTOFF, 50, null)).isSameAs(page);
        // 컷오프가 정확히 지금이어도 된다(원천은 현재 시각 이하를 받는다).
        assertThat(processor.readCandidates(CUTOFF, NOW, 1, null)).isSameAs(page);
        verify(port).readCandidates(FROM, CUTOFF, 50, null);
        assertThat(processor.readCandidates(FROM, CUTOFF, 50, after)).isSameAs(page);
        verify(port).readCandidates(FROM, CUTOFF, 50, after);
    }

    @Test
    void requestsOutsideTheContractNeverReachPayment() {
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM, CUTOFF, 50, new Cursor(FROM.minusNanos(1_000), 1)));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM, CUTOFF, 50, new Cursor(CUTOFF, 1)));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(null, CUTOFF, 50, null));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM, null, 50, null));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(CUTOFF, CUTOFF, 50, null));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM.minusNanos(1_000), CUTOFF, 50, null));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM.plusNanos(1), CUTOFF, 50, null));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(Instant.EPOCH.minusSeconds(1), Instant.EPOCH.plusSeconds(1), 50, null));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM, CUTOFF, 0, null));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM, CUTOFF, 51, null));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM.plusSeconds(120), NOW.plusSeconds(1), 50, null));
        verifyNoInteractions(port);
    }
}
