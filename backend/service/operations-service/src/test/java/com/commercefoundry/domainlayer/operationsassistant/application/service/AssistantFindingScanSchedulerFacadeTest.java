package com.commercefoundry.domainlayer.operationsassistant.application.service;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.HIGH_VALUE_ORDER;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.OVERDUE_FULFILLMENT;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.PAYMENT_FAILURE_SPIKE;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.PAYMENT_UNKNOWN_STUCK;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.REPEATED_CANCELLATION;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.SHARED_SHIPPING_ADDRESS;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.UNRESOLVED_RETURN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.fulfillmentevidence.application.service.processor.FulfillmentEvidenceComparisonProcessor;
import com.commercefoundry.domainlayer.fulfillmentevidence.domain.model.OverdueFulfillmentCandidate;
import com.commercefoundry.domainlayer.fulfillmentevidence.domain.model.OverdueFulfillmentCandidatePage;
import com.commercefoundry.domainlayer.notification.application.service.processor.AdminNotificationRecipientProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.OperatorNotificationRecipientProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.OperatorSummaryNotificationProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.OperatorSummaryNotificationPushProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.PaymentApprovalOutcomeSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingScanProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingStateProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingTypePolicy;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.HighValueOrderSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.PaymentUnknownSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.RepeatedCancellationSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.SharedShippingAddressSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.UnresolvedReturnSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingScanLockPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.HighValueOrderFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.HighValueOrderSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.OverdueFulfillmentFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.PaymentApprovalOutcomeSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.PaymentFailureSpikeFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.PaymentUnknownSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.PaymentUnknownStuckFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.RepeatedCancellationFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.RepeatedCancellationSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.SharedShippingAddressFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.SharedShippingAddressSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.UnresolvedReturnFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.UnresolvedReturnSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.HighValueOrderCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.HighValueOrderCandidatePage;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentApprovalOutcomes;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidatePage;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.RepeatedCancellationMember;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.RepeatedCancellationMemberPage;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.SharedShippingAddressGroup;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.SharedShippingAddressGroupPage;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidatePage;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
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
    /** 결제 아이디(PG 주문번호와 같은 값) — 로그에 없는지 찾는다. */
    private static final long PAYMENT = 9_007_199_254_741_997L;
    /** 회원 아이디 — 로그에 없는지 찾는다. */
    private static final long MEMBER = 9_007_199_254_742_991L;

    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final AssistantFindingStateProcessor states = mock(AssistantFindingStateProcessor.class);
    private final FulfillmentEvidenceComparisonProcessor evidence = mock(FulfillmentEvidenceComparisonProcessor.class);
    private final UnresolvedReturnSourceProcessor returnSource = mock(UnresolvedReturnSourceProcessor.class);
    private final PaymentUnknownSourceProcessor paymentSource = mock(PaymentUnknownSourceProcessor.class);
    private final RepeatedCancellationSourceProcessor cancellationSource = mock(RepeatedCancellationSourceProcessor.class);
    private final HighValueOrderSourceProcessor highValueOrderSource = mock(HighValueOrderSourceProcessor.class);
    private final SharedShippingAddressSourceProcessor sharedAddressSource = mock(SharedShippingAddressSourceProcessor.class);
    private final PaymentApprovalOutcomeSourceProcessor approvalOutcomeSource = mock(PaymentApprovalOutcomeSourceProcessor.class);
    private final OperatorNotificationRecipientProcessor recipients = mock(OperatorNotificationRecipientProcessor.class);
    private final AdminNotificationRecipientProcessor adminRecipients = mock(AdminNotificationRecipientProcessor.class);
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
        return facade(overdueEnabled, returnsEnabled, false, clock, scans);
    }

    private AssistantFindingScanSchedulerFacade facade(
        boolean overdueEnabled, boolean returnsEnabled, boolean paymentsEnabled, Clock clock, AssistantFindingScanProcessor scans
    ) {
        return facade(overdueEnabled, returnsEnabled, paymentsEnabled, false, clock, scans);
    }

    private AssistantFindingScanSchedulerFacade facade(
        boolean overdueEnabled, boolean returnsEnabled, boolean paymentsEnabled, boolean cancellationsEnabled, Clock clock, AssistantFindingScanProcessor scans
    ) {
        return facade(overdueEnabled, returnsEnabled, paymentsEnabled, cancellationsEnabled, false, clock, scans);
    }

    private AssistantFindingScanSchedulerFacade facade(
        boolean overdueEnabled, boolean returnsEnabled, boolean paymentsEnabled, boolean cancellationsEnabled, boolean highValuesEnabled,
        Clock clock, AssistantFindingScanProcessor scans
    ) {
        return facade(overdueEnabled, returnsEnabled, paymentsEnabled, cancellationsEnabled, highValuesEnabled, false, clock, scans);
    }

    private AssistantFindingScanSchedulerFacade facade(
        boolean overdueEnabled, boolean returnsEnabled, boolean paymentsEnabled, boolean cancellationsEnabled, boolean highValuesEnabled,
        boolean sharedAddressesEnabled, Clock clock, AssistantFindingScanProcessor scans
    ) {
        return facade(overdueEnabled, returnsEnabled, paymentsEnabled, cancellationsEnabled, highValuesEnabled, sharedAddressesEnabled, false, clock, scans);
    }

    private AssistantFindingScanSchedulerFacade facade(
        boolean overdueEnabled, boolean returnsEnabled, boolean paymentsEnabled, boolean cancellationsEnabled, boolean highValuesEnabled,
        boolean sharedAddressesEnabled, boolean paymentFailuresEnabled, Clock clock, AssistantFindingScanProcessor scans
    ) {
        var properties = new AssistantFindingProperties(new AssistantFindingProperties.Scan(true, null, null, null),
            new AssistantFindingProperties.OverdueFulfillment(overdueEnabled, null, null, null, null, null),
            new AssistantFindingProperties.UnresolvedReturn(returnsEnabled, null, null, null, null, null, null),
            new AssistantFindingProperties.PaymentUnknownStuck(paymentsEnabled, null, null),
            new AssistantFindingProperties.RepeatedCancellation(cancellationsEnabled, null, null, null),
            new AssistantFindingProperties.HighValueOrder(highValuesEnabled, null, null, null, null),
            new AssistantFindingProperties.SharedShippingAddress(sharedAddressesEnabled, null, null, null),
            new AssistantFindingProperties.PaymentFailureSpike(paymentFailuresEnabled, null, null, null, null));
        return new AssistantFindingScanSchedulerFacade(scans, new OverdueFulfillmentFindingProcessor(properties, clock),
            new UnresolvedReturnFindingProcessor(properties, clock), states, new AssistantFindingTypePolicy(properties), evidence, returnSource,
            new PaymentUnknownStuckFindingProcessor(properties, clock), paymentSource, new RepeatedCancellationFindingProcessor(properties, clock), cancellationSource,
            new HighValueOrderFindingProcessor(properties, clock), highValueOrderSource,
            new SharedShippingAddressFindingProcessor(properties, clock), sharedAddressSource,
            new PaymentFailureSpikeFindingProcessor(properties, clock), approvalOutcomeSource,
            recipients, adminRecipients, summaries, push, transactions);
    }

    private AssistantFindingScanSchedulerFacade paymentsOnly(AssistantFindingScanLockPort lock) {
        return facade(false, false, true, Clock.fixed(NOW, ZoneOffset.UTC), new AssistantFindingScanProcessor(lock));
    }

    private AssistantFindingScanSchedulerFacade cancellationsOnly(AssistantFindingScanLockPort lock) {
        return facade(false, false, false, true, Clock.fixed(NOW, ZoneOffset.UTC), new AssistantFindingScanProcessor(lock));
    }

    private static RepeatedCancellationMember cancellationMember(long offset) {
        return new RepeatedCancellationMember(MEMBER + offset, 4, NOW.minus(Duration.ofHours(3)));
    }

    /** 반복 취소 회원 반영 결과 — 새로 연 회원 하나가 알림 대기다. */
    private static AssistantFindingRecordResult cancellationPendingResult() {
        var item = new AssistantFindingObservation.Item(MEMBER, NOW.minus(Duration.ofHours(3)), 1, AssistantFinding.Severity.WARNING);
        var opened = AssistantFinding.open(40L, REPEATED_CANCELLATION, item, NOW);
        var saved = new AssistantFinding(opened.id(), opened.type(), opened.sourceId(), opened.status(), opened.stage(), opened.severity(), null, 1,
            opened.occurredAt(), opened.firstDetectedAt(), opened.lastSeenAt(), null, 0L);
        return new AssistantFindingRecordResult(null, new AssistantFindingScan(REPEATED_CANCELLATION, NOW, NOW, null, null, 0L), 1, 0, 0, 0, 0, 1,
            List.of(saved));
    }

    private void paymentSourceReturnsOneManualReview() {
        var startedAt = NOW.minus(Duration.ofMinutes(5));
        when(paymentSource.readCandidates(any(), any(), anyInt(), any())).thenReturn(new PaymentUnknownCandidatePage(
            List.of(new PaymentUnknownCandidate(PAYMENT, startedAt, PaymentUnknownCandidate.Reason.MANUAL_REVIEW)), false));
    }

    /** 결제 결과 미확정 반영 결과 — 알림 대기(알린 단계 null)가 있어도 이 종류는 알리지 않는다. */
    private static AssistantFindingRecordResult paymentPendingResult() {
        var item = new AssistantFindingObservation.Item(PAYMENT, NOW.minus(Duration.ofMinutes(5)), 2, AssistantFinding.Severity.CRITICAL);
        var opened = AssistantFinding.open(30L, PAYMENT_UNKNOWN_STUCK, item, NOW);
        var saved = new AssistantFinding(opened.id(), opened.type(), opened.sourceId(), opened.status(), opened.stage(), opened.severity(), null, 1,
            opened.occurredAt(), opened.firstDetectedAt(), opened.lastSeenAt(), null, 0L);
        return new AssistantFindingRecordResult(null, new AssistantFindingScan(PAYMENT_UNKNOWN_STUCK, NOW, NOW, null, null, 0L), 1, 0, 0, 0, 0, 1,
            List.of(saved));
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

        verifyNoInteractions(recipients, adminRecipients, evidence, returnSource, paymentSource, cancellationSource, highValueOrderSource, sharedAddressSource,
            approvalOutcomeSource, states, summaries, push, transactions);
    }

    @Test
    void stuckPaymentsAreRecordedWithoutAskingForRecipientsOrNotifyingAnyone(CapturedOutput output) {
        var locked = new ArrayList<AssistantFindingType>();
        paymentSourceReturnsOneManualReview();
        when(states.record(any())).thenReturn(paymentPendingResult());

        paymentsOnly((type, action) -> {
            locked.add(type);
            action.run();
        }).scan();

        assertThat(locked).containsExactly(PAYMENT_UNKNOWN_STUCK);
        // 창은 승인 요청 시작 시각 [관측 − 1분 − 90일, 관측 − 1분) 을 50건씩 읽는다.
        verify(paymentSource).readCandidates(NOW.minus(Duration.ofMinutes(1)).minus(Duration.ofDays(90)), NOW.minus(Duration.ofMinutes(1)), 50, null);
        var observation = ArgumentCaptor.forClass(AssistantFindingObservation.class);
        verify(states).record(observation.capture());
        assertThat(observation.getValue().type()).isEqualTo(PAYMENT_UNKNOWN_STUCK);
        assertThat(observation.getValue().items()).singleElement().satisfies(item -> {
            assertThat(item.sourceId()).isEqualTo(PAYMENT);
            assertThat(item.stage()).isEqualTo(2);
            assertThat(item.severity()).isEqualTo(AssistantFinding.Severity.CRITICAL);
        });
        verify(transactions).commit(status);
        // 수신자(auth) · 알림 저장 · 알림 표시 · 전달이 모두 없다 — 결제 이상 알림이 이미 알린다.
        verifyNoInteractions(recipients, summaries, push, evidence, returnSource);
        verify(states, never()).markAlerted(any(), anyList());
        assertThat(output.getAll()).contains("assistant_finding_scan_recorded type=PAYMENT_UNKNOWN_STUCK complete=true seen=1 alerts=0")
            .doesNotContain("assistant_finding_alert_deferred").doesNotContain(Long.toString(PAYMENT));
    }

    @Test
    void aStuckPaymentSourceFailureOnlyRecordsTheScanReasonWithAFixedCodeAndNoPaymentId(CapturedOutput output) {
        when(paymentSource.readCandidates(any(), any(), anyInt(), any()))
            .thenThrow(new PaymentUnknownSourceException(PaymentUnknownSourceException.Reason.FORBIDDEN));

        paymentsOnly((type, action) -> action.run()).scan();

        verify(states).recordSourceFailure(PAYMENT_UNKNOWN_STUCK, NOW, "SOURCE_UNAVAILABLE");
        verify(states, never()).record(any());
        verifyNoInteractions(recipients, summaries, push);
        assertThat(output.getAll()).contains("assistant_finding_scan_failed type=PAYMENT_UNKNOWN_STUCK reason=source source_reason=FORBIDDEN pages=0")
            .doesNotContain("Exception").doesNotContain("\tat ").doesNotContain(Long.toString(PAYMENT));
    }

    @Test
    void anUnexpectedStuckPaymentFailureLogsNoPaymentId(CapturedOutput output) {
        when(paymentSource.readCandidates(any(), any(), anyInt(), any())).thenThrow(new IllegalStateException("synthetic payment " + PAYMENT));

        paymentsOnly((type, action) -> action.run()).scan();

        verify(states).recordSourceFailure(PAYMENT_UNKNOWN_STUCK, NOW, "SOURCE_UNAVAILABLE");
        assertThat(output.getAll()).contains("assistant_finding_scan_failed type=PAYMENT_UNKNOWN_STUCK reason=source source_reason=UNEXPECTED")
            .doesNotContain("synthetic payment").doesNotContain(Long.toString(PAYMENT)).doesNotContain("Exception");
    }

    @Test
    void otherTypesFailingDoNotStopTheStuckPaymentScanAndItsFailureDoesNotStopThem() {
        // 미출고는 락 실패, 반품은 원천 실패 — 결제 결과 미확정은 그대로 돈다.
        var locked = new ArrayList<AssistantFindingType>();
        AssistantFindingScanLockPort lock = (type, action) -> {
            locked.add(type);
            if (type == OVERDUE_FULFILLMENT) {
                throw new IllegalStateException("synthetic lock");
            }
            action.run();
        };
        when(returnSource.readCandidates(any(), any(), anyInt())).thenThrow(new IllegalStateException("synthetic source"));
        when(recipients.findRecipients(AdminPermission.ORDER_READ)).thenReturn(OPERATORS);
        paymentSourceReturnsOneManualReview();
        when(states.record(any())).thenReturn(paymentPendingResult());

        facade(true, true, true, Clock.fixed(NOW, ZoneOffset.UTC), new AssistantFindingScanProcessor(lock)).scan();

        assertThat(locked).containsExactly(OVERDUE_FULFILLMENT, UNRESOLVED_RETURN, PAYMENT_UNKNOWN_STUCK);
        verify(states).recordSourceFailure(UNRESOLVED_RETURN, NOW, "SOURCE_UNAVAILABLE");
        verify(states).record(any());
        verify(recipients).findRecipients(AdminPermission.ORDER_READ);
        verify(recipients, never()).findRecipients(AdminPermission.SETTLEMENT_READ);

        // 거꾸로 결제 원천이 실패해도 먼저 돈 종류는 이미 제 몫을 끝냈다 — 결제 실패는 스캔 밖으로 새지 않는다.
        when(paymentSource.readCandidates(any(), any(), anyInt(), any())).thenThrow(new IllegalStateException("synthetic payment"));
        assertThatCode(() -> facade(true, true, true, Clock.fixed(NOW, ZoneOffset.UTC), new AssistantFindingScanProcessor(lock)).scan())
            .doesNotThrowAnyException();
        verify(states).recordSourceFailure(PAYMENT_UNKNOWN_STUCK, NOW, "SOURCE_UNAVAILABLE");
    }

    @Test
    void repeatedCancellationsAlertOrderReadersWithCountsOnlyAndNoMemberId(CapturedOutput output) {
        var locked = new ArrayList<AssistantFindingType>();
        when(recipients.findRecipients(AdminPermission.ORDER_READ)).thenReturn(OPERATORS);
        when(cancellationSource.readMembers(any(), any(), anyInt(), anyLong(), anyInt()))
            .thenReturn(new RepeatedCancellationMemberPage(List.of(cancellationMember(0)), false));
        var result = cancellationPendingResult();
        when(states.record(any())).thenReturn(result);
        var notification = Notification.create(141L, new NotificationRequest(NotificationKind.ANOMALY, NotificationSeverity.WARNING, "요약",
            RepeatedCancellationFindingProcessor.LINK_PATH, 41L, RepeatedCancellationFindingProcessor.SOURCE_TYPE, 141L));
        var title = ArgumentCaptor.forClass(String.class);
        when(summaries.fanOut(eq(OPERATORS), eq(NotificationKind.ANOMALY), eq(NotificationSeverity.WARNING), title.capture(),
            eq("/admin/claims?type=CANCELLATION"), eq("ASSISTANT_REPEATED_CANCELLATION"))).thenReturn(List.of(notification));

        cancellationsOnly((type, action) -> {
            locked.add(type);
            action.run();
        }).scan();

        assertThat(locked).containsExactly(REPEATED_CANCELLATION);
        // 수신자는 클레임 화면 권한 ORDER_READ 운영자. 창은 취소 접수 시각 [관측 − 30일, 관측 − 1분), 하한 3, 첫 쪽 커서 0, 50명씩.
        verify(recipients).findRecipients(AdminPermission.ORDER_READ);
        verify(cancellationSource).readMembers(NOW.minus(Duration.ofDays(30)), NOW.minus(Duration.ofMinutes(1)), 3, 0L, 50);
        var observation = ArgumentCaptor.forClass(AssistantFindingObservation.class);
        verify(states).record(observation.capture());
        assertThat(observation.getValue().complete()).isTrue();
        assertThat(observation.getValue().items()).singleElement().satisfies(item -> {
            assertThat(item.sourceId()).isEqualTo(MEMBER);
            assertThat(item.stage()).isEqualTo(1);
            assertThat(item.severity()).isEqualTo(AssistantFinding.Severity.WARNING);
        });
        verify(states).markAlerted(REPEATED_CANCELLATION, result.pendingAlerts());
        verify(transactions).commit(status);
        verify(push).push(List.of(notification));
        assertThat(title.getValue()).isEqualTo("최근 30일 동안 주문 3건 이상에 결제 후 취소를 접수한 회원 1명을 새로 확인했습니다. 취소 클레임을 확인해 주세요.")
            .doesNotContain(Long.toString(MEMBER));
        verifyNoInteractions(evidence, returnSource, paymentSource);
        assertThat(output.getAll()).contains("assistant_finding_scan_recorded type=REPEATED_CANCELLATION complete=true seen=1 alerts=1")
            .doesNotContain(Long.toString(MEMBER));
    }

    @Test
    void repeatedCancellationPagesFollowTheMemberKeyset() {
        var full = LongStream.range(0, 50).mapToObj(AssistantFindingScanSchedulerFacadeTest::cancellationMember).toList();
        when(cancellationSource.readMembers(any(), any(), anyInt(), eq(0L), anyInt())).thenReturn(new RepeatedCancellationMemberPage(full, true));
        when(cancellationSource.readMembers(any(), any(), anyInt(), eq(MEMBER + 49), anyInt()))
            .thenReturn(new RepeatedCancellationMemberPage(List.of(cancellationMember(60)), false));
        when(states.record(any())).thenReturn(AssistantFindingRecordResult.rejected(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION, null));

        cancellationsOnly((type, action) -> action.run()).scan();

        verify(cancellationSource).readMembers(NOW.minus(Duration.ofDays(30)), NOW.minus(Duration.ofMinutes(1)), 3, MEMBER + 49, 50);
        var observation = ArgumentCaptor.forClass(AssistantFindingObservation.class);
        verify(states).record(observation.capture());
        assertThat(observation.getValue().complete()).isTrue();
        assertThat(observation.getValue().items()).hasSize(51);
    }

    @Test
    void aRepeatedCancellationSourceFailureOnlyRecordsTheScanReasonWithAFixedCodeAndNoMemberId(CapturedOutput output) {
        when(recipients.findRecipients(AdminPermission.ORDER_READ)).thenReturn(OPERATORS);
        when(cancellationSource.readMembers(any(), any(), anyInt(), anyLong(), anyInt()))
            .thenThrow(new RepeatedCancellationSourceException(RepeatedCancellationSourceException.Reason.INVALID_RESPONSE));

        cancellationsOnly((type, action) -> action.run()).scan();

        verify(states).recordSourceFailure(REPEATED_CANCELLATION, NOW, "SOURCE_UNAVAILABLE");
        verify(states, never()).record(any());
        verifyNoInteractions(summaries, push);
        assertThat(output.getAll())
            .contains("assistant_finding_scan_failed type=REPEATED_CANCELLATION reason=source source_reason=INVALID_RESPONSE pages=0")
            .doesNotContain("Exception").doesNotContain("\tat ").doesNotContain(Long.toString(MEMBER));
    }

    @Test
    void otherTypesFailingDoNotStopTheRepeatedCancellationScanAndItsFailureDoesNotStopThem(CapturedOutput output) {
        // 미출고는 락 실패, 반품은 원천 실패, 결제 결과 미확정은 정상 — 뒤에 도는 반복 취소 회원은 그대로 돈다.
        var locked = new ArrayList<AssistantFindingType>();
        AssistantFindingScanLockPort lock = (type, action) -> {
            locked.add(type);
            if (type == OVERDUE_FULFILLMENT) {
                throw new IllegalStateException("synthetic lock");
            }
            action.run();
        };
        when(returnSource.readCandidates(any(), any(), anyInt())).thenThrow(new IllegalStateException("synthetic source"));
        when(recipients.findRecipients(AdminPermission.ORDER_READ)).thenReturn(OPERATORS);
        paymentSourceReturnsOneManualReview();
        when(cancellationSource.readMembers(any(), any(), anyInt(), anyLong(), anyInt()))
            .thenReturn(new RepeatedCancellationMemberPage(List.of(cancellationMember(0)), false));
        when(states.record(any())).thenReturn(AssistantFindingRecordResult.rejected(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION, null));

        facade(true, true, true, true, Clock.fixed(NOW, ZoneOffset.UTC), new AssistantFindingScanProcessor(lock)).scan();

        assertThat(locked).containsExactly(OVERDUE_FULFILLMENT, UNRESOLVED_RETURN, PAYMENT_UNKNOWN_STUCK, REPEATED_CANCELLATION);
        verify(states).recordSourceFailure(UNRESOLVED_RETURN, NOW, "SOURCE_UNAVAILABLE");
        verify(cancellationSource).readMembers(any(), any(), eq(3), eq(0L), eq(50));
        // 반품 · 반복 취소 회원이 각각 ORDER_READ 수신자를 묻는다(종류별 독립).
        verify(recipients, times(2)).findRecipients(AdminPermission.ORDER_READ);

        // 거꾸로 반복 취소 회원 원천이 예상 밖으로 실패해도 스캔 밖으로 새지 않고, 앞의 종류는 이미 제 몫을 끝냈다.
        when(cancellationSource.readMembers(any(), any(), anyInt(), anyLong(), anyInt())).thenThrow(new IllegalStateException("synthetic member " + MEMBER));
        assertThatCode(() -> facade(true, true, true, true, Clock.fixed(NOW, ZoneOffset.UTC), new AssistantFindingScanProcessor(lock)).scan())
            .doesNotThrowAnyException();
        verify(states).recordSourceFailure(REPEATED_CANCELLATION, NOW, "SOURCE_UNAVAILABLE");
        assertThat(output.getAll()).contains("assistant_finding_scan_failed type=REPEATED_CANCELLATION reason=source source_reason=UNEXPECTED")
            .doesNotContain("synthetic member").doesNotContain(Long.toString(MEMBER));
    }

    private AssistantFindingScanSchedulerFacade highValuesOnly() {
        return facade(false, false, false, false, true, Clock.fixed(NOW, ZoneOffset.UTC), new AssistantFindingScanProcessor((type, action) -> action.run()));
    }

    private void highValueSourceReturnsOneOrder() {
        when(highValueOrderSource.readCandidates(any(), any(), anyLong(), anyLong(), anyLong(), anyInt()))
            .thenReturn(new HighValueOrderCandidatePage(List.of(new HighValueOrderCandidate(ORDER, NOW.minus(Duration.ofHours(3)))), false));
    }

    @Test
    void highValueOrdersAlertOrderReadersWithTheCountOnly(CapturedOutput output) {
        when(recipients.findRecipients(AdminPermission.ORDER_READ)).thenReturn(OPERATORS);
        highValueSourceReturnsOneOrder();
        var item = new AssistantFindingObservation.Item(ORDER, NOW.minus(Duration.ofHours(3)), 1, AssistantFinding.Severity.WARNING);
        var result = new AssistantFindingRecordResult(null, new AssistantFindingScan(HIGH_VALUE_ORDER, NOW, NOW, null, null, 0L), 1, 0, 0, 0, 0, 1,
            List.of(AssistantFinding.open(50L, HIGH_VALUE_ORDER, item, NOW)));
        when(states.record(any())).thenReturn(result);
        // 실제 알림 요청 검증(길이 · 경로 형식)을 지나는 링크다.
        var notification = Notification.create(151L, new NotificationRequest(NotificationKind.ANOMALY, NotificationSeverity.WARNING, "요약",
            HighValueOrderFindingProcessor.LINK_PATH, 41L, HighValueOrderFindingProcessor.SOURCE_TYPE, 151L));
        var title = ArgumentCaptor.forClass(String.class);
        when(summaries.fanOut(eq(OPERATORS), eq(NotificationKind.ANOMALY), eq(NotificationSeverity.WARNING), title.capture(),
            eq("/admin/assistant/findings?type=HIGH_VALUE_ORDER"), eq("ASSISTANT_HIGH_VALUE_ORDER"))).thenReturn(List.of(notification));

        highValuesOnly().scan();

        // 창은 주문 생성 시각 [관측 − 31일, 관측 − 1분), 하한 1,000,000원 · 100,000센트, 첫 쪽 커서 0, 50건씩.
        verify(highValueOrderSource).readCandidates(NOW.minus(Duration.ofDays(31)), NOW.minus(Duration.ofMinutes(1)), 1_000_000L, 100_000L, 0L, 50);
        var observation = ArgumentCaptor.forClass(AssistantFindingObservation.class);
        verify(states).record(observation.capture());
        assertThat(observation.getValue().complete()).isTrue();
        assertThat(observation.getValue().items()).containsExactly(item);
        verify(states).markAlerted(HIGH_VALUE_ORDER, result.pendingAlerts());
        verify(push).push(List.of(notification));
        assertThat(title.getValue()).isEqualTo("결제 금액이 기준 이상인 출고 전 주문 1건을 새로 확인했습니다. 출고 전에 주문을 확인해 주세요.");
        verifyNoInteractions(evidence, returnSource, paymentSource, cancellationSource);
        assertThat(output.getAll()).contains("assistant_finding_scan_recorded type=HIGH_VALUE_ORDER complete=true seen=1 alerts=1")
            .doesNotContain(Long.toString(ORDER));
    }

    @Test
    void highValueOrderPagesFollowTheOrderKeyset() {
        var full = LongStream.range(0, 50).mapToObj(offset -> new HighValueOrderCandidate(ORDER + offset, NOW.minus(Duration.ofHours(3)))).toList();
        when(highValueOrderSource.readCandidates(any(), any(), anyLong(), anyLong(), eq(0L), anyInt())).thenReturn(new HighValueOrderCandidatePage(full, true));
        when(highValueOrderSource.readCandidates(any(), any(), anyLong(), anyLong(), eq(ORDER + 49), anyInt()))
            .thenReturn(new HighValueOrderCandidatePage(List.of(new HighValueOrderCandidate(ORDER + 60, NOW.minus(Duration.ofHours(3)))), false));
        when(states.record(any())).thenReturn(AssistantFindingRecordResult.rejected(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION, null));

        highValuesOnly().scan();

        var observation = ArgumentCaptor.forClass(AssistantFindingObservation.class);
        verify(states).record(observation.capture());
        assertThat(observation.getValue().complete()).isTrue();
        assertThat(observation.getValue().items()).hasSize(51);
    }

    @Test
    void aHighValueOrderSourceFailureOnlyRecordsTheScanReasonWithAFixedCode(CapturedOutput output) {
        when(highValueOrderSource.readCandidates(any(), any(), anyLong(), anyLong(), anyLong(), anyInt()))
            .thenThrow(new HighValueOrderSourceException(HighValueOrderSourceException.Reason.INVALID_RESPONSE));

        highValuesOnly().scan();

        verify(states).recordSourceFailure(HIGH_VALUE_ORDER, NOW, "SOURCE_UNAVAILABLE");
        verify(states, never()).record(any());
        verifyNoInteractions(summaries, push);
        assertSafeLog(output, "assistant_finding_scan_failed type=HIGH_VALUE_ORDER reason=source source_reason=INVALID_RESPONSE pages=0", "고액 주문 원천");
    }

    @Test
    void theHighValueOrderScanRunsAfterAndIndependentlyOfTheOtherTypes(CapturedOutput output) {
        var locked = new ArrayList<AssistantFindingType>();
        AssistantFindingScanLockPort lock = (type, action) -> {
            locked.add(type);
            if (type == OVERDUE_FULFILLMENT) {
                throw new IllegalStateException("synthetic lock");
            }
            action.run();
        };
        when(returnSource.readCandidates(any(), any(), anyInt())).thenThrow(new IllegalStateException("synthetic source"));
        when(paymentSource.readCandidates(any(), any(), anyInt(), any())).thenThrow(new IllegalStateException("synthetic source"));
        when(cancellationSource.readMembers(any(), any(), anyInt(), anyLong(), anyInt())).thenThrow(new IllegalStateException("synthetic source"));
        highValueSourceReturnsOneOrder();
        when(states.record(any())).thenReturn(AssistantFindingRecordResult.rejected(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION, null));

        facade(true, true, true, true, true, Clock.fixed(NOW, ZoneOffset.UTC), new AssistantFindingScanProcessor(lock)).scan();

        assertThat(locked).containsExactly(OVERDUE_FULFILLMENT, UNRESOLVED_RETURN, PAYMENT_UNKNOWN_STUCK, REPEATED_CANCELLATION, HIGH_VALUE_ORDER);
        verify(states).record(any());
        verify(states, never()).recordSourceFailure(eq(HIGH_VALUE_ORDER), any(), any());

        // 거꾸로 고액 주문 원천이 예상 밖으로 실패해도 스캔 밖으로 새지 않고, 예외 원문 없이 고정 사유만 남긴다.
        when(highValueOrderSource.readCandidates(any(), any(), anyLong(), anyLong(), anyLong(), anyInt()))
            .thenThrow(new IllegalStateException("synthetic order " + ORDER));
        assertThatCode(() -> highValuesOnly().scan()).doesNotThrowAnyException();
        verify(states).recordSourceFailure(HIGH_VALUE_ORDER, NOW, "SOURCE_UNAVAILABLE");
        assertSafeLog(output, "assistant_finding_scan_failed type=HIGH_VALUE_ORDER reason=source source_reason=UNEXPECTED", "synthetic order");
    }

    private AssistantFindingScanSchedulerFacade sharedAddressesOnly() {
        return facade(false, false, false, false, false, true, Clock.fixed(NOW, ZoneOffset.UTC), new AssistantFindingScanProcessor((type, action) -> action.run()));
    }

    private void sharedAddressSourceReturnsOneGroup() {
        when(sharedAddressSource.readGroups(any(), any(), anyInt(), anyLong(), anyInt()))
            .thenReturn(new SharedShippingAddressGroupPage(List.of(new SharedShippingAddressGroup(ORDER, 4, NOW.minus(Duration.ofHours(3)))), false));
    }

    @Test
    void sharedShippingAddressesAlertOrderReadersWithTheWindowMinimumAndCountOnly(CapturedOutput output) {
        when(recipients.findRecipients(AdminPermission.ORDER_READ)).thenReturn(OPERATORS);
        sharedAddressSourceReturnsOneGroup();
        var item = new AssistantFindingObservation.Item(ORDER, NOW.minus(Duration.ofHours(3)), 1, AssistantFinding.Severity.WARNING);
        var result = new AssistantFindingRecordResult(null, new AssistantFindingScan(SHARED_SHIPPING_ADDRESS, NOW, NOW, null, null, 0L), 1, 0, 0, 0, 0, 1,
            List.of(AssistantFinding.open(50L, SHARED_SHIPPING_ADDRESS, item, NOW)));
        when(states.record(any())).thenReturn(result);
        // 실제 알림 요청 검증(출처 종류 길이 · 경로 형식)을 지나는 값이다.
        var notification = Notification.create(151L, new NotificationRequest(NotificationKind.ANOMALY, NotificationSeverity.WARNING, "요약",
            SharedShippingAddressFindingProcessor.LINK_PATH, 41L, SharedShippingAddressFindingProcessor.SOURCE_TYPE, 151L));
        var title = ArgumentCaptor.forClass(String.class);
        when(summaries.fanOut(eq(OPERATORS), eq(NotificationKind.ANOMALY), eq(NotificationSeverity.WARNING), title.capture(),
            eq("/admin/assistant/findings?type=SHARED_SHIPPING_ADDRESS"), eq("ASSISTANT_SHARED_ADDRESS"))).thenReturn(List.of(notification));

        sharedAddressesOnly().scan();

        // 창은 주문 생성 시각 [관측 − 30일, 관측 − 1분), 하한 3명, 첫 쪽 커서 0, 50묶음씩.
        verify(sharedAddressSource).readGroups(NOW.minus(Duration.ofDays(30)), NOW.minus(Duration.ofMinutes(1)), 3, 0L, 500);
        var observation = ArgumentCaptor.forClass(AssistantFindingObservation.class);
        verify(states).record(observation.capture());
        assertThat(observation.getValue().complete()).isTrue();
        assertThat(observation.getValue().items()).containsExactly(item);
        verify(states).markAlerted(SHARED_SHIPPING_ADDRESS, result.pendingAlerts());
        verify(push).push(List.of(notification));
        assertThat(title.getValue()).isEqualTo("최근 30일 동안 계정 3개 이상이 함께 쓴 배송지 1곳을 새로 확인했습니다. 주문을 확인해 주세요.");
        verifyNoInteractions(evidence, returnSource, paymentSource, cancellationSource, highValueOrderSource);
        assertThat(output.getAll()).contains("assistant_finding_scan_recorded type=SHARED_SHIPPING_ADDRESS complete=true seen=1 alerts=1")
            .doesNotContain(Long.toString(ORDER));
    }

    @Test
    void aTruncatedSharedShippingAddressPageIsReadOnceAndRecordedAsAnIncompleteObservation() {
        var full = LongStream.range(0, 500).mapToObj(offset -> new SharedShippingAddressGroup(ORDER + offset, 3, NOW.minus(Duration.ofHours(3)))).toList();
        when(sharedAddressSource.readGroups(any(), any(), anyInt(), anyLong(), anyInt())).thenReturn(new SharedShippingAddressGroupPage(full, true));
        when(states.record(any())).thenReturn(AssistantFindingRecordResult.rejected(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION, null));

        sharedAddressesOnly().scan();

        var observation = ArgumentCaptor.forClass(AssistantFindingObservation.class);
        verify(states).record(observation.capture());
        // 원천은 부를 때마다 창 전체를 묶으므로 남은 묶음이 있어도 다음 쪽을 부르지 않는다.
        verify(sharedAddressSource).readGroups(any(), any(), anyInt(), anyLong(), anyInt());
        assertThat(observation.getValue().incompleteReason()).isEqualTo("MAX_PAGES");
        assertThat(observation.getValue().items()).hasSize(500);
    }

    @Test
    void aSharedShippingAddressSourceFailureOnlyRecordsTheScanReasonWithAFixedCode(CapturedOutput output) {
        // 계약 위반 · 예상 밖 실패 · 하한 미만 묶음(원천이 하한을 어김) 모두 스캔 밖으로 새지 않고 고정 사유만 남긴다.
        when(sharedAddressSource.readGroups(any(), any(), anyInt(), anyLong(), anyInt()))
            .thenThrow(new SharedShippingAddressSourceException(SharedShippingAddressSourceException.Reason.INVALID_RESPONSE))
            .thenThrow(new IllegalStateException("synthetic order " + ORDER))
            .thenReturn(new SharedShippingAddressGroupPage(List.of(new SharedShippingAddressGroup(ORDER, 2, NOW.minus(Duration.ofHours(3)))), false));

        for (int attempt = 0; attempt < 3; attempt++) {
            assertThatCode(() -> sharedAddressesOnly().scan()).doesNotThrowAnyException();
        }

        verify(states, times(3)).recordSourceFailure(SHARED_SHIPPING_ADDRESS, NOW, "SOURCE_UNAVAILABLE");
        verify(states, never()).record(any());
        verifyNoInteractions(summaries, push);
        assertSafeLog(output, "assistant_finding_scan_failed type=SHARED_SHIPPING_ADDRESS reason=source source_reason=INVALID_RESPONSE pages=0", "같은 배송지 묶음 원천");
        assertSafeLog(output, "assistant_finding_scan_failed type=SHARED_SHIPPING_ADDRESS reason=source source_reason=UNEXPECTED", "synthetic order");
    }

    @Test
    void theSharedShippingAddressScanRunsAfterAndIndependentlyOfTheOtherTypes() {
        var locked = new ArrayList<AssistantFindingType>();
        AssistantFindingScanLockPort lock = (type, action) -> {
            locked.add(type);
            if (type != SHARED_SHIPPING_ADDRESS) {
                throw new IllegalStateException("synthetic lock");
            }
            action.run();
        };
        sharedAddressSourceReturnsOneGroup();
        when(states.record(any())).thenReturn(AssistantFindingRecordResult.rejected(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION, null));

        facade(true, true, true, true, true, true, Clock.fixed(NOW, ZoneOffset.UTC), new AssistantFindingScanProcessor(lock)).scan();

        assertThat(locked).containsExactly(OVERDUE_FULFILLMENT, UNRESOLVED_RETURN, PAYMENT_UNKNOWN_STUCK, REPEATED_CANCELLATION, HIGH_VALUE_ORDER,
            SHARED_SHIPPING_ADDRESS);
        verify(states).record(any());
    }

    private AssistantFindingScanSchedulerFacade paymentFailuresOnly() {
        return facade(false, false, false, false, false, false, true, Clock.fixed(NOW, ZoneOffset.UTC),
            new AssistantFindingScanProcessor((type, action) -> action.run()));
    }

    /** 원화 실패 12 · 승인 3(80%) — 기준(10건 · 50%) 이상. */
    private void approvalOutcomesSpikeInWon() {
        when(approvalOutcomeSource.readOutcomes(any(), any())).thenReturn(new PaymentApprovalOutcomes(
            List.of(new PaymentApprovalOutcomes.CurrencyOutcome(CurrencyCode.KRW, 12, 3, NOW.minus(Duration.ofMinutes(5))))));
    }

    /** 결제 실패 급증 반영 결과 — 새로 연 원화 결과 하나가 알림 대기다. */
    private static AssistantFindingRecordResult spikePendingResult() {
        var item = new AssistantFindingObservation.Item(1L, NOW.minus(Duration.ofMinutes(5)), 1, AssistantFinding.Severity.WARNING);
        return new AssistantFindingRecordResult(null, new AssistantFindingScan(PAYMENT_FAILURE_SPIKE, NOW, NOW, null, null, 0L), 1, 0, 0, 0, 0, 1,
            List.of(AssistantFinding.open(60L, PAYMENT_FAILURE_SPIKE, item, NOW)));
    }

    @Test
    void paymentFailureSpikesAlertAdminsOnlyThroughTheAdminRecipientLookup(CapturedOutput output) {
        when(adminRecipients.findRecipients(AdminPermission.SETTLEMENT_READ)).thenReturn(List.of(71L));
        approvalOutcomesSpikeInWon();
        var result = spikePendingResult();
        when(states.record(any())).thenReturn(result);
        // 실제 알림 요청 검증(출처 종류 길이 · 경로 형식)을 지나는 값이다.
        var notification = Notification.create(161L, new NotificationRequest(NotificationKind.ANOMALY, NotificationSeverity.WARNING, "요약",
            PaymentFailureSpikeFindingProcessor.LINK_PATH, 71L, PaymentFailureSpikeFindingProcessor.SOURCE_TYPE, 161L));
        when(summaries.fanOut(List.of(71L), NotificationKind.ANOMALY, NotificationSeverity.WARNING,
            "최근 1시간 동안 원화 결제의 승인 실패가 기준(실패 주문 10건 · 실패율 50%) 이상입니다. 결제 목록을 확인해 주세요.",
            "/admin/payments?status=FAILED", "ASSISTANT_PAYMENT_FAILURE_SPIKE")).thenReturn(List.of(notification));

        paymentFailuresOnly().scan();

        // 집계 창은 [관측 − 1시간, 관측 − 1분), 저장 경계의 창 시작은 관측 − 31일이다.
        verify(approvalOutcomeSource).readOutcomes(NOW.minus(Duration.ofHours(1)), NOW.minus(Duration.ofMinutes(1)));
        var observation = ArgumentCaptor.forClass(AssistantFindingObservation.class);
        verify(states).record(observation.capture());
        assertThat(observation.getValue().complete()).isTrue();
        assertThat(observation.getValue().windowStart()).isEqualTo(NOW.minus(Duration.ofDays(31)));
        verify(states).markAlerted(PAYMENT_FAILURE_SPIKE, result.pendingAlerts());
        verify(push).push(List.of(notification));
        // 운영자(매니저 · 스태프 포함) 조회와 다른 종류의 원천은 부르지 않는다.
        verifyNoInteractions(recipients, evidence, returnSource, paymentSource, cancellationSource, highValueOrderSource, sharedAddressSource);
        assertThat(output.getAll()).contains("assistant_finding_scan_recorded type=PAYMENT_FAILURE_SPIKE complete=true seen=1 alerts=1");
    }

    @Test
    void openCurrenciesAreReadAfterTheSourceAndHeldBelowTheOpeningThreshold() {
        when(adminRecipients.findRecipients(AdminPermission.SETTLEMENT_READ)).thenReturn(List.of(71L));
        when(approvalOutcomeSource.readOutcomes(any(), any())).thenReturn(new PaymentApprovalOutcomes(List.of(
            new PaymentApprovalOutcomes.CurrencyOutcome(CurrencyCode.KRW, 5, 0, NOW.minus(Duration.ofMinutes(5))),
            new PaymentApprovalOutcomes.CurrencyOutcome(CurrencyCode.USD, 5, 0, NOW.minus(Duration.ofMinutes(5))))));
        when(states.findOpenSourceIds(PAYMENT_FAILURE_SPIKE)).thenReturn(Set.of(1L));
        when(states.record(any())).thenReturn(AssistantFindingRecordResult.rejected(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION, null));

        paymentFailuresOnly().scan();

        var observation = ArgumentCaptor.forClass(AssistantFindingObservation.class);
        var order = inOrder(approvalOutcomeSource, states);
        order.verify(approvalOutcomeSource).readOutcomes(any(), any());
        order.verify(states).findOpenSourceIds(PAYMENT_FAILURE_SPIKE);
        order.verify(states).record(observation.capture());
        assertThat(observation.getValue().items()).extracting(AssistantFindingObservation.Item::sourceId).containsExactly(1L);
    }

    @Test
    void anUnreadableOpenListNeitherClosesNorAlerts(CapturedOutput output) {
        approvalOutcomesSpikeInWon();
        when(states.findOpenSourceIds(any())).thenThrow(new IllegalStateException("synthetic storage"));

        assertThatCode(() -> paymentFailuresOnly().scan()).doesNotThrowAnyException();

        verify(states, never()).record(any());
        verify(states, never()).recordSourceFailure(any(), any(), any());
        verifyNoInteractions(summaries, push);
        assertSafeLog(output, "assistant_finding_scan_failed type=PAYMENT_FAILURE_SPIKE reason=storage", "synthetic storage");
    }

    @Test
    void anAdminRecipientFailureStillRecordsTheSpikeAndDefersTheAlert(CapturedOutput output) {
        when(adminRecipients.findRecipients(any())).thenThrow(new IllegalStateException("synthetic auth"));
        approvalOutcomesSpikeInWon();
        when(states.record(any())).thenReturn(spikePendingResult());

        paymentFailuresOnly().scan();

        verify(states).record(any());
        verify(states, never()).markAlerted(any(), any());
        verifyNoInteractions(recipients, summaries, push);
        assertSafeLog(output, "assistant_finding_alert_deferred type=PAYMENT_FAILURE_SPIKE reason=recipient pending=1", "synthetic auth");
    }

    @Test
    void anApprovalOutcomeSourceFailureOnlyRecordsTheScanReasonWithAFixedCode(CapturedOutput output) {
        when(approvalOutcomeSource.readOutcomes(any(), any()))
            .thenThrow(new PaymentApprovalOutcomeSourceException(PaymentApprovalOutcomeSourceException.Reason.INVALID_RESPONSE))
            .thenThrow(new IllegalStateException("synthetic outcome"));

        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatCode(() -> paymentFailuresOnly().scan()).doesNotThrowAnyException();
        }

        verify(states, times(2)).recordSourceFailure(PAYMENT_FAILURE_SPIKE, NOW, "SOURCE_UNAVAILABLE");
        verify(states, never()).record(any());
        verifyNoInteractions(summaries, push);
        assertSafeLog(output, "assistant_finding_scan_failed type=PAYMENT_FAILURE_SPIKE reason=source source_reason=INVALID_RESPONSE", "결제 승인 결과 집계 원천");
        assertSafeLog(output, "assistant_finding_scan_failed type=PAYMENT_FAILURE_SPIKE reason=source source_reason=UNEXPECTED", "synthetic outcome");
    }

    @Test
    void thePaymentFailureSpikeScanRunsLastAndIndependentlyOfTheOtherTypes() {
        var locked = new ArrayList<AssistantFindingType>();
        AssistantFindingScanLockPort lock = (type, action) -> {
            locked.add(type);
            if (type != PAYMENT_FAILURE_SPIKE) {
                throw new IllegalStateException("synthetic lock");
            }
            action.run();
        };
        approvalOutcomesSpikeInWon();
        when(states.record(any())).thenReturn(AssistantFindingRecordResult.rejected(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION, null));

        facade(true, true, true, true, true, true, true, Clock.fixed(NOW, ZoneOffset.UTC), new AssistantFindingScanProcessor(lock)).scan();

        assertThat(locked).containsExactly(OVERDUE_FULFILLMENT, UNRESOLVED_RETURN, PAYMENT_UNKNOWN_STUCK, REPEATED_CANCELLATION, HIGH_VALUE_ORDER,
            SHARED_SHIPPING_ADDRESS, PAYMENT_FAILURE_SPIKE);
        verify(states).record(any());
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
