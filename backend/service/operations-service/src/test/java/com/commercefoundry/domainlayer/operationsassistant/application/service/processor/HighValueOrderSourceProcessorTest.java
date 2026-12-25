package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.operationsassistant.application.port.out.HighValueOrderSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.HighValueOrderCandidatePage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 고액 주문 원천 조회 (#224) — 원천 계약 밖 요청(범위 · 정밀도 · 31일 · 하한 · 커서 · 상한 · 미래 컷오프)은 order 를 부르기 전에 막는다. */
class HighValueOrderSourceProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    private static final Instant CUTOFF = NOW.minus(Duration.ofMinutes(1));
    private static final Instant FROM = CUTOFF.minus(Duration.ofDays(31));

    private final HighValueOrderSourcePort port = mock(HighValueOrderSourcePort.class);
    private final HighValueOrderSourceProcessor processor = new HighValueOrderSourceProcessor(port, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void aRequestInsideTheContractIsForwardedUnchanged() {
        var page = new HighValueOrderCandidatePage(List.of(), false);
        when(port.readCandidates(FROM, CUTOFF, 1L, 1L, 0L, 50)).thenReturn(page);
        when(port.readCandidates(CUTOFF, NOW, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, 1)).thenReturn(page);

        // 31일 창 · 통화별 하한 1 · 커서 0 · 상한 50 그대로 받는다.
        assertThat(processor.readCandidates(FROM, CUTOFF, 1L, 1L, 0L, 50)).isSameAs(page);
        // 컷오프가 정확히 지금이어도 된다(원천은 현재 시각 이하를 받는다).
        assertThat(processor.readCandidates(CUTOFF, NOW, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, 1)).isSameAs(page);
        verify(port).readCandidates(FROM, CUTOFF, 1L, 1L, 0L, 50);
    }

    @Test
    void requestsOutsideTheContractNeverReachOrder() {
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(null, CUTOFF, 1L, 1L, 0L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM, null, 1L, 1L, 0L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(CUTOFF, CUTOFF, 1L, 1L, 0L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM.minusNanos(1_000), CUTOFF, 1L, 1L, 0L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM.plusNanos(1), CUTOFF, 1L, 1L, 0L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(Instant.EPOCH.minusSeconds(1), Instant.EPOCH.plusSeconds(1), 1L, 1L, 0L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM, CUTOFF, 0L, 1L, 0L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM, CUTOFF, 1L, 0L, 0L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM, CUTOFF, 1L, 1L, -1L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM, CUTOFF, 1L, 1L, 0L, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM, CUTOFF, 1L, 1L, 0L, 51));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM.plusSeconds(120), NOW.plusSeconds(1), 1L, 1L, 0L, 50));
        verifyNoInteractions(port);
    }
}
