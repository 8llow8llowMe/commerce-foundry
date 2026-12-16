package com.commercefoundry.domainlayer.order.application.service;

import static org.mockito.Mockito.*;
import com.commercefoundry.domainlayer.order.application.model.OrderConfirmationCandidate;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderAutoConfirmationProcessor;
import com.commercefoundry.global.properties.OrderAutoConfirmationProperties;
import java.time.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.OptimisticLockingFailureException;

class OrderAutoConfirmationFacadeTest {
    @Test
    void fixesMicrosecondNowAndCutoffAndContinuesAfterFailureWithBoundedKeyset() {
        var processor = mock(OrderAutoConfirmationProcessor.class);
        var clock = mock(Clock.class);
        Instant now = Instant.parse("2026-11-02T00:00:00.123456789Z");
        // 조회 · 건별 확정은 실행 시작에 한 번 고정한 같은 (now, cutoff) 를 쓴다 — 재접수 유예 기한(#722)은 now, 기본 기한은 cutoff 와 비교한다
        Instant fixedNow = Instant.parse("2026-11-02T00:00:00.123456Z");
        Instant cutoff = Instant.parse("2026-10-26T00:00:00.123456Z");
        when(clock.instant()).thenReturn(now, now.plusSeconds(999));
        var a = new OrderConfirmationCandidate(1, cutoff);
        var b = new OrderConfirmationCandidate(2, cutoff);
        var c = new OrderConfirmationCandidate(3, cutoff);
        when(processor.findDue(fixedNow, cutoff, null, 2)).thenReturn(List.of(a, b));
        when(processor.findDue(fixedNow, cutoff, b, 2)).thenReturn(List.of(c, new OrderConfirmationCandidate(4, cutoff)));
        when(processor.confirm(1, fixedNow, cutoff)).thenThrow(new IllegalStateException("private row message"));
        when(processor.confirm(2, fixedNow, cutoff)).thenThrow(new OptimisticLockingFailureException("race"));
        var settings = new OrderAutoConfirmationProperties(true, Duration.ofDays(7), Duration.ofHours(1), 2, 2, Duration.ofDays(7), Duration.ofDays(30));
        new OrderAutoConfirmationFacade(processor, settings, clock).confirmDeliveredOrders();
        verify(processor).confirm(3, fixedNow, cutoff);
        verify(processor).confirm(4, fixedNow, cutoff);
        verify(processor, times(2)).findDue(eq(fixedNow), eq(cutoff), any(), eq(2));
        verify(clock).instant();
    }
}
