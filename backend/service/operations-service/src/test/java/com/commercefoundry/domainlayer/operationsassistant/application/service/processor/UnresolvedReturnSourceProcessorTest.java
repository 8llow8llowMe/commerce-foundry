package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.operationsassistant.application.port.out.UnresolvedReturnSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidatePage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 미처리 반품 원천 조회 (#224 P2) — 원천 계약 밖 요청(범위 · 정밀도 · 상한 · 미래 컷오프)은 order 를 부르기 전에 막는다. */
class UnresolvedReturnSourceProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    private static final Instant CUTOFF = NOW.minus(Duration.ofMinutes(1));
    private static final Instant FROM = CUTOFF.minus(Duration.ofDays(31));

    private final UnresolvedReturnSourcePort port = mock(UnresolvedReturnSourcePort.class);
    private final UnresolvedReturnSourceProcessor processor = new UnresolvedReturnSourceProcessor(port, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void aRequestInsideTheContractIsForwardedUnchanged() {
        var page = new UnresolvedReturnCandidatePage(List.of(), null, false);
        when(port.readCandidates(CUTOFF, NOW, 1)).thenReturn(page);
        when(port.readCandidates(FROM, CUTOFF, 50)).thenReturn(page);

        assertThat(processor.readCandidates(FROM, CUTOFF, 50)).isSameAs(page);
        // 컷오프가 정확히 지금이어도 된다(원천은 현재 시각 이하를 받는다).
        assertThat(processor.readCandidates(CUTOFF, NOW, 1)).isSameAs(page);
        verify(port).readCandidates(FROM, CUTOFF, 50);
    }

    @Test
    void requestsOutsideTheContractNeverReachOrder() {
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(null, CUTOFF, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM, null, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(CUTOFF, CUTOFF, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM.minusNanos(1_000), CUTOFF, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM.plusNanos(1), CUTOFF, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(Instant.EPOCH.minusSeconds(1), Instant.EPOCH.plusSeconds(1), 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM.minusSeconds(1), CUTOFF, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM, CUTOFF, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM, CUTOFF, 51));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readCandidates(FROM.plusSeconds(120), NOW.plusSeconds(1), 50));
        verifyNoInteractions(port);
    }
}
