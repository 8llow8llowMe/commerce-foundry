package com.commercefoundry.domainlayer.cart.application.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.cart.application.service.processor.CartAbandonmentProcessor;
import com.commercefoundry.domainlayer.cart.domain.model.CartAbandonmentCandidate;
import com.commercefoundry.global.properties.CartAbandonmentScanProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CartAbandonmentScanFacadeTest {

    @Test
    void retainsRoundCutoffAfterReadFailureAndAcrossFullPagesUntilWrap() {
        var processor = mock(CartAbandonmentProcessor.class);
        var clock = mock(Clock.class);
        Instant eligibleFrom = Instant.parse("2026-11-01T00:00:00Z");
        Instant now = Instant.parse("2026-11-02T01:00:00.000000999Z");
        var idleFor = Duration.ofDays(1);
        Instant firstCutoff = now.minus(idleFor).truncatedTo(ChronoUnit.MICROS);
        Instant secondNow = now.plusSeconds(120);
        var row = new CartAbandonmentCandidate(1L, UUID.randomUUID(), firstCutoff);
        var properties = new CartAbandonmentScanProperties(eligibleFrom, idleFor, Duration.ofMinutes(1), 1);
        when(clock.instant()).thenReturn(now, secondNow);
        when(processor.findDue(eligibleFrom, firstCutoff, eligibleFrom, 0, 1))
            .thenThrow(new IllegalStateException("synthetic page read failure")).thenReturn(List.of(row));
        when(processor.findDue(eligibleFrom, firstCutoff, row.lastActivityAt(), row.memberId(), 1)).thenReturn(List.of());
        Instant nextCutoff = secondNow.minus(idleFor).truncatedTo(ChronoUnit.MICROS);
        when(processor.findDue(eligibleFrom, nextCutoff, eligibleFrom, 0, 1)).thenReturn(List.of());
        var scanner = new CartAbandonmentScanSchedulerFacade(processor, properties, clock);

        assertThatThrownBy(scanner::scanOnePage).isInstanceOf(IllegalStateException.class);
        scanner.scanOnePage();
        scanner.scanOnePage();
        scanner.scanOnePage();

        var order = inOrder(processor, clock);
        order.verify(clock).instant();
        order.verify(processor, times(2)).findDue(eligibleFrom, firstCutoff, eligibleFrom, 0, 1);
        order.verify(processor).recordScannedCandidate(row, eligibleFrom, firstCutoff, idleFor);
        order.verify(processor).findDue(eligibleFrom, firstCutoff, row.lastActivityAt(), row.memberId(), 1);
        order.verify(clock).instant();
        order.verify(processor).findDue(eligibleFrom, nextCutoff, eligibleFrom, 0, 1);
    }
}
