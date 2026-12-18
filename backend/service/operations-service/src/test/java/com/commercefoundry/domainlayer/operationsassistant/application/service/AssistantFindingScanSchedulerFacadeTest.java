package com.commercefoundry.domainlayer.operationsassistant.application.service;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.OVERDUE_FULFILLMENT;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.UNRESOLVED_RETURN;
import static org.assertj.core.api.Assertions.assertThat;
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
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingTypePolicy;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.UnresolvedReturnSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingScanLockPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.OverdueFulfillmentFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.UnresolvedReturnFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.UnresolvedReturnSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidatePage;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * 스캔 Facade 의 조율 · 실패 분기 (#224 P1-3). 저장 · 알림의 실제 행 결과는 {@code AssistantFindingScanH2Test} 가 본다.
 * 여기서는 트랜잭션 경계(롤백 뒤 밖에서 건너뜀 · 커밋 뒤에만 전달)와 수신자 목록의 출처, 실패 로그의 고정 사유를 본다.
 * 실패 경로는 로그에 예외 원문(시험의 {@code synthetic …} 메시지)과 주문 아이디가 없는지 함께 확인한다.
 */
@ExtendWith(OutputCaptureExtension.class)
class AssistantFindingScanSchedulerFacadeTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    /** 주문 아이디는 로그에서 찾을 수 있게 다른 숫자와 겹치지 않는 값으로 둔다. */
    private static final long ORDER = 9_007_199_254_740_993L;
    private static final List<Long> OPERATORS = List.of(41L, 42L);

    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final AssistantFindingStateProcessor states = mock(AssistantFindingStateProcessor.class);
    private final FulfillmentEvidenceComparisonProcessor evidence = mock(FulfillmentEvidenceComparisonProcessor.class);
    private final UnresolvedReturnSourceProcessor returnSource = mock(UnresolvedReturnSourceProcessor.class);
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
        return facade(enabled, false, (type, action) -> action.run());
    }

    private AssistantFindingScanSchedulerFacade facade(boolean overdueEnabled, boolean returnsEnabled, AssistantFindingScanLockPort lock) {
        return facade(overdueEnabled, returnsEnabled, Clock.fixed(NOW, ZoneOffset.UTC), new AssistantFindingScanProcessor(lock));
    }

    private AssistantFindingScanSchedulerFacade facade(boolean enabled, Clock clock, AssistantFindingScanProcessor scans) {
        return facade(enabled, false, clock, scans);
    }

    private AssistantFindingScanSchedulerFacade facade(boolean overdueEnabled, boolean returnsEnabled, Clock clock, AssistantFindingScanProcessor scans) {
        var properties = new AssistantFindingProperties(new AssistantFindingProperties.Scan(true, null, null, null),
            new AssistantFindingProperties.OverdueFulfillment(overdueEnabled, null, null, null, null, null),
            new AssistantFindingProperties.UnresolvedReturn(returnsEnabled, null, null, null, null, null, null));
        return new AssistantFindingScanSchedulerFacade(scans, new OverdueFulfillmentFindingProcessor(properties, clock),
            new UnresolvedReturnFindingProcessor(properties, clock), states, new AssistantFindingTypePolicy(properties), evidence, returnSource, recipients, summaries,
            push, transactions);
    }

    /** 실패 로그가 고정 사유만 담는다 — 예외 원문 · 주문 아이디 · 스택 트레이스가 없다. */
    private static void assertSafeLog(CapturedOutput output, String expected, String rawMessage) {
        assertThat(output.getAll()).contains(expected).doesNotContain(rawMessage).doesNotContain(Long.toString(ORDER))
            .doesNotContain("Exception").doesNotContain("\tat ");
    }

    private void returnSourceReturnsOneFailedReturn() {
        var requestedAt = NOW.minus(Duration.ofHours(2));
        when(returnSource.readCandidates(any(), any(), anyInt())).thenReturn(new UnresolvedReturnCandidatePage(
            List.of(new UnresolvedReturnCandidate(8L, UnresolvedReturnCandidate.Status.REFUND_FAILED, requestedAt, requestedAt)), requestedAt, false));
    }

    private void sourceReturnsOneOrder() {
        var approvedAt = NOW.minus(Duration.ofHours(49));
        when(evidence.readOverdueCandidates(any(), any(), anyInt())).thenReturn(
            new OverdueFulfillmentCandidatePage(List.of(new OverdueFulfillmentCandidate(ORDER, approvedAt)), approvedAt, false, false));
    }

    private static AssistantFindingRecordResult pendingResult() {
        var item = new AssistantFindingObservation.Item(ORDER, NOW.minus(Duration.ofHours(49)), 1, AssistantFinding.Severity.WARNING);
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

        verifyNoInteractions(recipients, evidence, returnSource, states, summaries, push, transactions);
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
    void aStorageFailureSendsNothing(CapturedOutput output) {
        sourceReturnsOneOrder();
        when(states.record(any())).thenReturn(pendingResult());
        when(summaries.fanOut(anyList(), any(), any(), anyString(), anyString(), anyString())).thenReturn(notifications());
        when(states.markAlerted(any(), anyList())).thenThrow(new IllegalStateException("synthetic storage " + ORDER));

        assertThatCode(() -> facade(true).scan()).doesNotThrowAnyException();

        verify(transactions).rollback(status);
        verifyNoInteractions(push);
        assertSafeLog(output, "assistant_finding_scan_failed type=OVERDUE_FULFILLMENT reason=storage", "synthetic storage");
    }

    @Test
    void aStaleRecordIsLoggedAsSkippedNotRecorded(CapturedOutput output) {
        sourceReturnsOneOrder();
        when(states.record(any())).thenReturn(AssistantFindingRecordResult.rejected(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION,
            new AssistantFindingScan(OVERDUE_FULFILLMENT, NOW, NOW, null, null, 3L)));

        facade(true).scan();

        verify(transactions).commit(status);
        verify(states, never()).markAlerted(any(), anyList());
        verifyNoInteractions(summaries, push);
        assertThat(output.getAll()).contains("assistant_finding_scan_skipped type=OVERDUE_FULFILLMENT reason=stale")
            .doesNotContain("assistant_finding_scan_recorded");
    }

    @Test
    void aFailureWhileTakingTheLockIsTheOnlyLockReason(CapturedOutput output) {
        var failingLock = new AssistantFindingScanProcessor((type, action) -> {
            throw new IllegalStateException("synthetic lock " + ORDER);
        });

        assertThatCode(() -> facade(true, Clock.fixed(NOW, ZoneOffset.UTC), failingLock).scan()).doesNotThrowAnyException();

        verifyNoInteractions(recipients, evidence, states, summaries, push, transactions);
        assertSafeLog(output, "assistant_finding_scan_failed type=OVERDUE_FULFILLMENT reason=lock", "synthetic lock");
    }

    @Test
    void anUnexpectedFailureInsideTheLockIsNotReportedAsALockFailure(CapturedOutput output) {
        var brokenClock = mock(Clock.class);
        when(brokenClock.instant()).thenThrow(new IllegalStateException("synthetic clock " + ORDER));

        assertThatCode(() -> facade(true, brokenClock, new AssistantFindingScanProcessor((type, action) -> action.run())).scan()).doesNotThrowAnyException();

        verifyNoInteractions(evidence, states, summaries, push, transactions);
        assertSafeLog(output, "assistant_finding_scan_failed type=OVERDUE_FULFILLMENT reason=unexpected", "synthetic clock");
        assertThat(output.getAll()).doesNotContain("reason=lock");
    }

    @Test
    void aSourceFailureOnlyRecordsTheScanReason(CapturedOutput output) {
        when(evidence.readOverdueCandidates(any(), any(), anyInt())).thenThrow(new IllegalStateException("synthetic source " + ORDER));

        facade(true).scan();

        assertSafeLog(output, "assistant_finding_scan_failed type=OVERDUE_FULFILLMENT reason=source", "synthetic source");

        verify(states).recordSourceFailure(OVERDUE_FULFILLMENT, NOW, "SOURCE_UNAVAILABLE");
        verify(states, never()).record(any());
        verify(transactions).commit(status);
        verifyNoInteractions(summaries, push);
    }

    @Test
    void aRecipientFailureStillRecordsButDefersTheAlert(CapturedOutput output) {
        sourceReturnsOneOrder();
        when(recipients.findRecipients(AdminPermission.FULFILLMENT_READ)).thenThrow(new IllegalStateException("synthetic auth " + ORDER));
        when(states.record(any())).thenReturn(pendingResult());

        facade(true).scan();

        assertSafeLog(output, "assistant_finding_recipient_failed type=OVERDUE_FULFILLMENT reason=recipient", "synthetic auth");
        assertThat(output.getAll()).contains("assistant_finding_alert_deferred type=OVERDUE_FULFILLMENT reason=recipient pending=1");

        verify(states).record(any());
        verify(states, never()).markAlerted(any(), anyList());
        verify(transactions).commit(status);
        verifyNoInteractions(summaries, push);
    }

    @Test
    void aDeliveryFailureAfterTheCommitIsSwallowed(CapturedOutput output) {
        sourceReturnsOneOrder();
        when(states.record(any())).thenReturn(pendingResult());
        when(summaries.fanOut(anyList(), any(), any(), anyString(), anyString(), anyString())).thenReturn(notifications());
        doThrow(new IllegalStateException("synthetic push " + ORDER)).when(push).push(anyList());

        assertThatCode(() -> facade(true).scan()).doesNotThrowAnyException();

        verify(transactions).commit(status);
        assertSafeLog(output, "assistant_finding_push_failed type=OVERDUE_FULFILLMENT reason=postcommit", "synthetic push");
        assertThat(output.getAll()).contains("assistant_finding_scan_recorded type=OVERDUE_FULFILLMENT complete=true seen=1 alerts=2");
    }

    @Test
    void eachTypeTakesItsOwnLockAndAnOverdueLockFailureDoesNotStopTheReturnScan() {
        var locked = new ArrayList<AssistantFindingType>();
        AssistantFindingScanLockPort lock = (type, action) -> {
            locked.add(type);
            if (type == OVERDUE_FULFILLMENT) {
                throw new IllegalStateException("synthetic lock");
            }
            action.run();
        };
        returnSourceReturnsOneFailedReturn();
        when(recipients.findRecipients(AdminPermission.ORDER_READ)).thenReturn(OPERATORS);
        when(states.record(any())).thenReturn(AssistantFindingRecordResult.rejected(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION, null));

        assertThatCode(() -> facade(true, true, lock).scan()).doesNotThrowAnyException();

        assertThat(locked).containsExactly(OVERDUE_FULFILLMENT, UNRESOLVED_RETURN);
        verifyNoInteractions(evidence);
        verify(recipients, never()).findRecipients(AdminPermission.FULFILLMENT_READ);
        verify(recipients).findRecipients(AdminPermission.ORDER_READ);
        verify(returnSource).readCandidates(any(), any(), eq(50));
        verify(states).record(any());
    }

    @Test
    void anOverdueSourceFailureStillLetsTheReturnScanRecordAndAlertOrderReaders() {
        when(evidence.readOverdueCandidates(any(), any(), anyInt())).thenThrow(new IllegalStateException("synthetic source"));
        returnSourceReturnsOneFailedReturn();
        when(recipients.findRecipients(AdminPermission.ORDER_READ)).thenReturn(List.of(51L));
        var item = new AssistantFindingObservation.Item(8L, NOW.minus(Duration.ofHours(2)), 3, AssistantFinding.Severity.CRITICAL);
        var opened = AssistantFinding.open(20L, UNRESOLVED_RETURN, item, NOW);
        var saved = new AssistantFinding(opened.id(), opened.type(), opened.sourceId(), opened.status(), opened.stage(), opened.severity(), null, 1,
            opened.occurredAt(), opened.firstDetectedAt(), opened.lastSeenAt(), null, 0L);
        var result = new AssistantFindingRecordResult(null, new AssistantFindingScan(UNRESOLVED_RETURN, NOW, NOW, null, null, 0L), 1, 0, 0, 0, 0, 1,
            List.of(saved));
        when(states.record(any())).thenReturn(result);
        var notification = Notification.create(151L, new NotificationRequest(NotificationKind.ANOMALY, NotificationSeverity.CRITICAL, "요약",
            UnresolvedReturnFindingProcessor.LINK_PATH, 51L, UnresolvedReturnFindingProcessor.SOURCE_TYPE, 151L));
        when(summaries.fanOut(eq(List.of(51L)), eq(NotificationKind.ANOMALY), eq(NotificationSeverity.CRITICAL), anyString(),
            eq("/admin/claims?type=RETURN"), eq("ASSISTANT_UNRESOLVED_RETURN"))).thenReturn(List.of(notification));

        facade(true, true, (type, action) -> action.run()).scan();

        verify(states).recordSourceFailure(OVERDUE_FULFILLMENT, NOW, "SOURCE_UNAVAILABLE");
        verify(states).markAlerted(UNRESOLVED_RETURN, List.of(saved));
        verify(push).push(List.of(notification));
        // 반품 창은 접수 시각 [관측 − 1분 − 31일, 관측 − 1분) 이다.
        verify(returnSource).readCandidates(NOW.minus(Duration.ofMinutes(1)).minus(Duration.ofDays(31)), NOW.minus(Duration.ofMinutes(1)), 50);
    }

    @Test
    void aReturnSourceFailureOnlyRecordsTheReturnScanReason() {
        when(returnSource.readCandidates(any(), any(), anyInt())).thenThrow(new IllegalStateException("synthetic source"));

        facade(false, true, (type, action) -> action.run()).scan();

        verify(states).recordSourceFailure(UNRESOLVED_RETURN, NOW, "SOURCE_UNAVAILABLE");
        verify(states, never()).record(any());
        verifyNoInteractions(evidence, summaries, push);
    }

    @Test
    void aReturnSourceFailureLogsOnlyTheFixedSourceReasonCode(CapturedOutput output) {
        when(returnSource.readCandidates(any(), any(), anyInt()))
            .thenThrow(new UnresolvedReturnSourceException(UnresolvedReturnSourceException.Reason.FORBIDDEN));

        facade(false, true, (type, action) -> action.run()).scan();

        assertThat(output.getAll()).contains("assistant_finding_scan_failed type=UNRESOLVED_RETURN reason=source source_reason=FORBIDDEN pages=0")
            .doesNotContain("Exception").doesNotContain("\tat ");
    }

    @Test
    void anUnexpectedOverdueFailureStillLetsTheReturnScanRun(CapturedOutput output) {
        // 첫 시각 읽기(미출고 순회 시작)만 실패한다 — 단계별로 잡지 못한 예외라 미출고는 reason=unexpected 로 끝나고 반품은 그대로 돈다.
        var clock = mock(Clock.class);
        when(clock.instant()).thenThrow(new IllegalStateException("synthetic clock")).thenReturn(NOW);
        returnSourceReturnsOneFailedReturn();
        when(states.record(any())).thenReturn(AssistantFindingRecordResult.rejected(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION, null));

        assertThatCode(() -> facade(true, true, clock, new AssistantFindingScanProcessor((type, action) -> action.run())).scan())
            .doesNotThrowAnyException();

        verifyNoInteractions(evidence);
        verify(returnSource).readCandidates(any(), any(), eq(50));
        assertThat(output.getAll()).contains("assistant_finding_scan_failed type=OVERDUE_FULFILLMENT reason=unexpected")
            .contains("assistant_finding_scan_skipped type=UNRESOLVED_RETURN reason=stale").doesNotContain("synthetic clock");
    }
}
