package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.operationsassistant.application.port.out.RepeatedCancellationSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.RepeatedCancellationMemberPage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 반복 취소 회원 원천 조회 (#224 P3-2) — 원천 계약 밖 요청(범위 · 정밀도 · 31일 · 하한 · 커서 · 상한 · 미래 컷오프)은 order 를 부르기 전에 막는다. */
class RepeatedCancellationSourceProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    private static final Instant CUTOFF = NOW.minus(Duration.ofMinutes(1));
    private static final Instant FROM = CUTOFF.minus(Duration.ofDays(31));

    private final RepeatedCancellationSourcePort port = mock(RepeatedCancellationSourcePort.class);
    private final RepeatedCancellationSourceProcessor processor = new RepeatedCancellationSourceProcessor(port, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void aRequestInsideTheContractIsForwardedUnchanged() {
        var page = new RepeatedCancellationMemberPage(List.of(), false);
        when(port.readMembers(FROM, CUTOFF, 2, 0L, 50)).thenReturn(page);
        when(port.readMembers(CUTOFF, NOW, 100, Long.MAX_VALUE, 1)).thenReturn(page);

        // 31일 창 · 하한 2 · 커서 0 · 상한 50 그대로 받는다.
        assertThat(processor.readMembers(FROM, CUTOFF, 2, 0L, 50)).isSameAs(page);
        // 컷오프가 정확히 지금이어도 된다(원천은 현재 시각 이하를 받는다).
        assertThat(processor.readMembers(CUTOFF, NOW, 100, Long.MAX_VALUE, 1)).isSameAs(page);
        verify(port).readMembers(FROM, CUTOFF, 2, 0L, 50);
    }

    @Test
    void requestsOutsideTheContractNeverReachOrder() {
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readMembers(null, CUTOFF, 3, 0L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readMembers(FROM, null, 3, 0L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readMembers(CUTOFF, CUTOFF, 3, 0L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readMembers(FROM.minusNanos(1_000), CUTOFF, 3, 0L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readMembers(FROM.plusNanos(1), CUTOFF, 3, 0L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readMembers(Instant.EPOCH.minusSeconds(1), Instant.EPOCH.plusSeconds(1), 3, 0L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readMembers(FROM, CUTOFF, 1, 0L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readMembers(FROM, CUTOFF, 101, 0L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readMembers(FROM, CUTOFF, 3, -1L, 50));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readMembers(FROM, CUTOFF, 3, 0L, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readMembers(FROM, CUTOFF, 3, 0L, 51));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.readMembers(FROM.plusSeconds(120), NOW.plusSeconds(1), 3, 0L, 50));
        verifyNoInteractions(port);
    }
}
