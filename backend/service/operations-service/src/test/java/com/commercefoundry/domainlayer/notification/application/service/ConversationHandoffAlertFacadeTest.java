package com.commercefoundry.domainlayer.notification.application.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.notification.application.command.ConversationHandoffAlertCommand;
import com.commercefoundry.domainlayer.notification.application.service.processor.ConversationHandoffAlertProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.PaymentAnomalyAlertPushProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.global.properties.CsHandoffAlertProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class ConversationHandoffAlertFacadeTest {

    private static final Instant NOW = Instant.parse("2026-11-29T01:00:00Z");
    private static final ConversationHandoffAlertCommand COMMAND = new ConversationHandoffAlertCommand(1001, 2002, NOW);
    private final ConversationHandoffAlertProcessor processor = mock(ConversationHandoffAlertProcessor.class);
    private final PaymentAnomalyAlertPushProcessor push = mock(PaymentAnomalyAlertPushProcessor.class);
    private final ConversationHandoffAlertFacade facade = new ConversationHandoffAlertFacade(processor, push,
        new CsHandoffAlertProperties(true, Duration.ofMinutes(10), null), Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void recipientsAreReadBeforeRecordingAndSavedAlertsArePushed() {
        var saved = List.of(Notification.create(1, new NotificationRequest(NotificationKind.CS_HANDOFF, NotificationSeverity.WARNING, "t", null, 7, "CS_HANDOFF", 1)));
        when(processor.recipients()).thenReturn(List.of(7L));
        when(processor.record(COMMAND, List.of(7L), NOW, Duration.ofMinutes(10))).thenReturn(saved);
        facade.receive(COMMAND);
        verify(push).enqueue(saved);
    }

    @Test
    void suppressedOrDuplicateHandoffsPushNothing() {
        when(processor.recipients()).thenReturn(List.of(7L));
        when(processor.record(any(), any(), any(), any())).thenReturn(List.of());
        facade.receive(COMMAND);
        verify(push, never()).enqueue(any());
    }

    @Test
    void recipientFailurePropagatesForConsumerRetryWithoutRecording() {
        when(processor.recipients()).thenThrow(new IllegalStateException("remote body"));
        assertThatThrownBy(() -> facade.receive(COMMAND)).isInstanceOf(IllegalStateException.class);
        verify(processor, never()).record(any(), any(), any(), any());
    }

    @Test
    void pushFailureKeepsPersistedAlerts() {
        var saved = List.of(Notification.create(1, new NotificationRequest(NotificationKind.CS_HANDOFF, NotificationSeverity.WARNING, "t", null, 7, "CS_HANDOFF", 1)));
        when(processor.recipients()).thenReturn(List.of(7L));
        when(processor.record(any(), any(), any(), any())).thenReturn(saved);
        doThrow(new IllegalStateException("stream")).when(push).enqueue(saved);
        assertThatCode(() -> facade.receive(COMMAND)).doesNotThrowAnyException();
    }
}
