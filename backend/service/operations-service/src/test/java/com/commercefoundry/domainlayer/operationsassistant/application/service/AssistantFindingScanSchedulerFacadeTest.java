package com.commercefoundry.domainlayer.operationsassistant.application.service;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.OVERDUE_FULFILLMENT;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.fulfillmentevidence.application.service.processor.FulfillmentEvidenceComparisonProcessor;
import com.commercefoundry.domainlayer.fulfillmentevidence.domain.model.OverdueFulfillmentCandidate;
import com.commercefoundry.domainlayer.fulfillmentevidence.domain.model.OverdueFulfillmentCandidatePage;
import com.commercefoundry.domainlayer.notification.application.service.processor.OperatorNotificationRecipientProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.OperatorSummaryNotificationProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.OperatorSummaryNotificationPushProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingScanProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingStateProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.OverdueFulfillmentFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * 스캔 Facade 의 조율 · 실패 분기 (#224 P1-3). 저장 · 알림의 실제 행 결과는 {@code AssistantFindingScanH2Test} 가 본다.
 * 여기서는 트랜잭션 경계(롤백 뒤 밖에서 건너뜀 · 커밋 뒤에만 전달)와 수신자 목록의 출처를 본다.
 */
class AssistantFindingScanSchedulerFacadeTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    private static final List<Long> OPERATORS = List.of(41L, 42L);

    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final AssistantFindingStateProcessor states = mock(AssistantFindingStateProcessor.class);
    private final FulfillmentEvidenceComparisonProcessor evidence = mock(FulfillmentEvidenceComparisonProcessor.class);
    private final OperatorNotificationRecipientProcessor recipients = mock(OperatorNotificationRecipientProcessor.class);
    private final OperatorSummaryNotificationProcessor summaries = mock(OperatorSummaryNotificationProcessor.class);
    private final OperatorSummaryNotificationPushProcessor push = mock(OperatorSummaryNotificationPushProcessor.class);
    private final SimpleTransactionStatus status = new SimpleTransactionStatus();

    @BeforeEach
    void wire() {
        when(transactions.getTransaction(any())).thenReturn(status);
        when(recipients.findRecipients(AdminPermission.FULFILLMENT_READ)).thenReturn(OPERATORS);
    }

    private AssistantFindingScanSchedulerFacade facade(boolean enabled) {
        var properties = new AssistantFindingProperties(null, new AssistantFindingProperties.OverdueFulfillment(enabled, null, null, null, null, null));
        var overdue = new OverdueFulfillmentFindingProcessor(properties, Clock.fixed(NOW, ZoneOffset.UTC));
        return new AssistantFindingScanSchedulerFacade(new AssistantFindingScanProcessor(Runnable::run), overdue, states, evidence, recipients, summaries, push,
            transactions);
    }

    private void sourceReturnsOneOrder() {
        var approvedAt = NOW.minus(Duration.ofHours(49));
        when(evidence.readOverdueCandidates(any(), any(), anyInt())).thenReturn(
            new OverdueFulfillmentCandidatePage(List.of(new OverdueFulfillmentCandidate(7L, approvedAt)), approvedAt, false, false));
    }

    private static AssistantFindingRecordResult pendingResult() {
        var item = new AssistantFindingObservation.Item(7L, NOW.minus(Duration.ofHours(49)), 1, AssistantFinding.Severity.WARNING);
        var opened = AssistantFinding.open(10L, OVERDUE_FULFILLMENT, item, NOW);
        var saved = new AssistantFinding(opened.id(), opened.type(), opened.sourceId(), opened.status(), opened.stage(), opened.severity(), null, 1,
            opened.occurredAt(), opened.firstDetectedAt(), opened.lastSeenAt(), null, 0L);
        var scan = new AssistantFindingScan(OVERDUE_FULFILLMENT, NOW, NOW, null, null, 0L);
        return new AssistantFindingRecordResult(null, scan, 1, 0, 0, 0, 0, 1, List.of(saved));
    }

    private static List<Notification> notifications() {
        return OPERATORS.stream().map(recipient -> Notification.create(recipient + 100, new NotificationRequest(NotificationKind.ANOMALY,
            NotificationSeverity.WARNING, "요약", "/admin/orders?status=PREPARING", recipient, "ASSISTANT_OVERDUE_FULFILLMENT", recipient + 100))).toList();
    }

    @Test
    void aDisabledDetectorDoesNothing() {
        facade(false).scan();

        verifyNoInteractions(recipients, evidence, states, summaries, push, transactions);
    }

    @Test
    void theRecipientsQueriedInTheScanAreTheOnlyOnesNotifiedAndDeliveryWaitsForTheCommit() {
        sourceReturnsOneOrder();
        var result = pendingResult();
        when(states.record(any())).thenReturn(result);
        var saved = notifications();
        when(summaries.fanOut(eq(OPERATORS), eq(NotificationKind.ANOMALY), eq(NotificationSeverity.WARNING), anyString(),
            eq("/admin/orders?status=PREPARING"), eq("ASSISTANT_OVERDUE_FULFILLMENT"))).thenReturn(saved);

        facade(true).scan();

        var order = inOrder(recipients, evidence, transactions, states, summaries, push);
        order.verify(recipients).findRecipients(AdminPermission.FULFILLMENT_READ);
        order.verify(evidence).readOverdueCandidates(any(), any(), eq(50));
        order.verify(transactions).getTransaction(any());
        order.verify(states).record(any());
        order.verify(summaries).fanOut(eq(OPERATORS), any(), any(), anyString(), anyString(), anyString());
        order.verify(states).markAlerted(OVERDUE_FULFILLMENT, result.pendingAlerts());
        order.verify(transactions).commit(status);
        order.verify(push).push(saved);
    }

    @Test
    void aBusyScanRowRollsBackAndIsSkippedOutsideTheTransaction() {
        sourceReturnsOneOrder();
        when(states.record(any())).thenThrow(new CannotAcquireLockException("synthetic busy"));

        assertThatCode(() -> facade(true).scan()).doesNotThrowAnyException();

        verify(transactions).rollback(status);
        verify(transactions, never()).commit(any());
        verify(summaries, never()).fanOut(anyList(), any(), any(), anyString(), anyString(), anyString());
        verify(states, never()).markAlerted(any(), anyList());
        verifyNoInteractions(push);
    }

    @Test
    void aStorageFailureSendsNothing() {
        sourceReturnsOneOrder();
        when(states.record(any())).thenReturn(pendingResult());
        when(summaries.fanOut(anyList(), any(), any(), anyString(), anyString(), anyString())).thenReturn(notifications());
        when(states.markAlerted(any(), anyList())).thenThrow(new IllegalStateException("synthetic storage"));

        assertThatCode(() -> facade(true).scan()).doesNotThrowAnyException();

        verify(transactions).rollback(status);
        verifyNoInteractions(push);
    }

    @Test
    void aSourceFailureOnlyRecordsTheScanReason() {
        when(evidence.readOverdueCandidates(any(), any(), anyInt())).thenThrow(new IllegalStateException("synthetic source"));

        facade(true).scan();

        verify(states).recordSourceFailure(OVERDUE_FULFILLMENT, NOW, "SOURCE_UNAVAILABLE");
        verify(states, never()).record(any());
        verify(transactions).commit(status);
        verifyNoInteractions(summaries, push);
    }

    @Test
    void aRecipientFailureStillRecordsButDefersTheAlert() {
        sourceReturnsOneOrder();
        when(recipients.findRecipients(AdminPermission.FULFILLMENT_READ)).thenThrow(new IllegalStateException("synthetic auth"));
        when(states.record(any())).thenReturn(pendingResult());

        facade(true).scan();

        verify(states).record(any());
        verify(states, never()).markAlerted(any(), anyList());
        verify(transactions).commit(status);
        verifyNoInteractions(summaries, push);
    }

    @Test
    void aDeliveryFailureAfterTheCommitIsSwallowed() {
        sourceReturnsOneOrder();
        when(states.record(any())).thenReturn(pendingResult());
        when(summaries.fanOut(anyList(), any(), any(), anyString(), anyString(), anyString())).thenReturn(notifications());
        doThrow(new IllegalStateException("synthetic push")).when(push).push(anyList());

        assertThatCode(() -> facade(true).scan()).doesNotThrowAnyException();

        verify(transactions).commit(status);
    }
}
