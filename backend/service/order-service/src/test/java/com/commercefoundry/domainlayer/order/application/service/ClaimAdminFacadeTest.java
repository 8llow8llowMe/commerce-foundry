package com.commercefoundry.domainlayer.order.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.response.ClaimAdminResponse;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.response.ClaimOrderSettlementPreviewResponse;
import com.commercefoundry.domainlayer.order.adapter.in.admin.presenter.ClaimAdminPresenter;
import com.commercefoundry.domainlayer.order.application.command.ClaimNoRefundConfirmationCommand;
import com.commercefoundry.domainlayer.order.application.command.ClaimOrderSettlementCommand;
import com.commercefoundry.domainlayer.order.application.command.ClaimRefundConfirmationCommand;
import com.commercefoundry.domainlayer.order.application.command.ClaimReturnApprovalCommand;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.ClaimAdminDetailInfo;
import com.commercefoundry.domainlayer.order.application.info.ClaimOrderSettlementPreviewInfo;
import com.commercefoundry.domainlayer.order.application.info.ClaimRefundConfirmationInfo;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimAdminAuditProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimAdminProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimAdminRecoveryProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimCancellationRejectionProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimCancellationVoidProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimManualNoRefundProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimOrderSettlementProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimRefundConfirmationPaymentProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimReturnDecisionProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderCancellationPipelineProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderCancellationProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Action;
import com.commercefoundry.domainlayer.order.domain.model.ManualNoRefundSource;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
import com.commercefoundry.domainlayer.order.domain.model.UnreconciledRefundEvidence;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * 어드민 다시 시도 · 수동 확정 · 종결 · 반품 승인 · 거절 · 결제 후 취소 거절의 단계 순서 · 실패 처리 · 감사 (#17). 선점 · 확정 · 승인 커밋 → 원격(트랜잭션 밖) → 현재 상세,
 * 취소 거절은 자격 확인 → 무환불 판정(트랜잭션 밖) → 거절 기록 → 현재 상세 순이고, '환불 없음' 수동 확정(#795)은 무환불 판정 자리에 payment 수동 봉인이 들어간다.
 */
class ClaimAdminFacadeTest {
    private static final long ADMIN = 9;

    private final ClaimAdminProcessor processor = mock(ClaimAdminProcessor.class);
    private final ClaimAdminRecoveryProcessor recovery = mock(ClaimAdminRecoveryProcessor.class);
    private final OrderCancellationProcessor cancellation = mock(OrderCancellationProcessor.class);
    private final OrderCancellationPipelineProcessor pipeline = mock(OrderCancellationPipelineProcessor.class);
    private final ClaimAdminPresenter presenter = mock(ClaimAdminPresenter.class);
    private final ClaimAdminAuditProcessor audit = mock(ClaimAdminAuditProcessor.class);
    private final ClaimReturnDecisionProcessor returnDecision = mock(ClaimReturnDecisionProcessor.class);
    private final ClaimCancellationRejectionProcessor cancellationRejection = mock(ClaimCancellationRejectionProcessor.class);
    private final ClaimCancellationVoidProcessor cancellationVoid = mock(ClaimCancellationVoidProcessor.class);
    private final ClaimRefundConfirmationPaymentProcessor refundConfirmationPayment = mock(ClaimRefundConfirmationPaymentProcessor.class);
    private final ClaimOrderSettlementProcessor orderSettlement = mock(ClaimOrderSettlementProcessor.class);
    private final ClaimManualNoRefundProcessor manualNoRefund = mock(ClaimManualNoRefundProcessor.class);
    private final ClaimAdminFacade facade = new ClaimAdminFacade(processor, recovery, cancellation, pipeline, presenter, audit, returnDecision,
        cancellationRejection, cancellationVoid, refundConfirmationPayment, orderSettlement, manualNoRefund);

    private final Claim held = mock(Claim.class);
    private final ClaimAdminDetailInfo detail = mock(ClaimAdminDetailInfo.class);
    private final ClaimAdminResponse response = mock(ClaimAdminResponse.class);

    private void prepared() {
        when(recovery.prepareRetry(2, 4)).thenReturn(held);
        when(processor.getDetail(2)).thenReturn(detail);
        when(presenter.toResponse(detail)).thenReturn(response);
    }

    @Test
    @DisplayName("선점한 클레임으로 원격 단계를 잇고, 끝난 뒤 다시 읽은 현재 상세를 내며 성공 감사를 남긴다")
    void retriesWithHeldClaimThenReturnsFreshDetail() {
        prepared();

        assertThat(facade.retry(2, 4, ADMIN)).isSameAs(response);

        InOrder order = inOrder(recovery, pipeline, processor, audit);
        order.verify(recovery).prepareRetry(2, 4);
        order.verify(pipeline).progress(held);
        order.verify(audit).retried(ADMIN, 2, true);
        order.verify(processor).getDetail(2);
        verify(cancellation, never()).recordAttemptFailure(any());
    }

    @Test
    @DisplayName("선점이 거절되면(409 · 503 · 404) 원격을 부르지 않고 실패 감사를 남긴 뒤 그대로 던진다")
    void prepareFailureIsAuditedAndRethrown() {
        OrderException conflict = new OrderException(OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        when(recovery.prepareRetry(2, 4)).thenThrow(conflict);

        assertThatThrownBy(() -> facade.retry(2, 4, ADMIN)).isSameAs(conflict);

        verify(pipeline, never()).progress(any());
        verify(audit).retried(ADMIN, 2, false);
    }

    @Test
    @DisplayName("원격 단계가 반영하지 못하고 끊기면 스케줄러처럼 미확정 한 번으로 세고 현재 상세 200 이다 — 클레임은 lease 로 남아 스케줄러가 잇는다")
    void interruptedProgressIsCountedOnce() {
        prepared();
        when(pipeline.progress(held)).thenThrow(new CannotCreateTransactionException("db down"));

        assertThat(facade.retry(2, 4, ADMIN)).isSameAs(response);

        verify(cancellation).recordAttemptFailure(held);
        verify(audit).retried(ADMIN, 2, true);
    }

    @Test
    @DisplayName("일반 OrderException 도 미확정 한 번으로 센다 — 실패 횟수 저장마저 실패해도 상세를 낸다")
    void countFailureFailureDoesNotBreakResponse() {
        prepared();
        when(pipeline.progress(held)).thenThrow(new OrderException(OrderErrorCode.NOT_FOUND_ORDER));
        org.mockito.Mockito.doThrow(new CannotCreateTransactionException("db down")).when(cancellation).recordAttemptFailure(held);

        assertThat(facade.retry(2, 4, ADMIN)).isSameAs(response);
    }

    @Test
    @DisplayName("확정 환불 미기록(503 ORDER_036)은 실패 횟수로 세지 않고 실패 감사와 함께 그대로 전달한다")
    void unrecordedConfirmedRefundIsPropagated() {
        prepared();
        OrderException unrecorded = new OrderException(OrderErrorCode.CANCELLATION_REFUND_RECORDING_UNAVAILABLE);
        when(pipeline.progress(held)).thenThrow(unrecorded);

        assertThatThrownBy(() -> facade.retry(2, 4, ADMIN)).isSameAs(unrecorded);

        verify(cancellation, never()).recordAttemptFailure(any());
        verify(audit).retried(ADMIN, 2, false);
    }

    // ---- 수동 환불 확정 · 복원 생략 종결 (#17 A3) ----

    private static final String REASON = "결제 관리 화면에서 취소 완료 확인";

    private void detailReady() {
        when(processor.getDetail(2)).thenReturn(detail);
        when(presenter.toResponse(detail)).thenReturn(response);
    }

    private static final ClaimRefundConfirmationCommand CONFIRMATION = new ClaimRefundConfirmationCommand(2, 4, REASON, ManualRefundChannel.OFF_PG, null,
        null);
    private final Claim confirmable = mock(Claim.class);

    /** tx1 통과 → payment 가 {@code recorded} 로 답한다 → tx2 는 {@code held} 를 돌려준다. */
    private void confirmationReady(ClaimRefundConfirmationInfo recorded) {
        when(recovery.prepareRefundConfirmation(2, 4, REASON, ADMIN)).thenReturn(confirmable);
        when(refundConfirmationPayment.recordExternalRefund(confirmable, ManualRefundChannel.OFF_PG, null)).thenReturn(recorded);
        when(recovery.confirmRefund(2, 4, REASON, ADMIN)).thenReturn(held);
        when(processor.getDetail(2)).thenReturn(detail);
        when(presenter.toResponse(detail, recorded)).thenReturn(response);
    }

    private void neverConfirmsInOrder() {
        verify(recovery, never()).confirmRefund(anyLong(), anyLong(), any(), anyLong());
        verify(pipeline, never()).progress(any());
        verify(cancellation, never()).recordAttemptFailure(any());
    }

    @Test
    @DisplayName("수동 환불 확정 — 자격 확인(tx1) → payment 기록(트랜잭션 밖) → 확정(tx2) → 재고 복원 → 성공 감사 → 다시 읽은 상세 + 이번 결제 기록 결과 순이다 (#693)")
    void confirmRefundRecordsPaymentBeforeConfirming() {
        ClaimRefundConfirmationInfo recorded = ClaimRefundConfirmationInfo.recorded(ManualRefundChannel.OFF_PG, true);
        confirmationReady(recorded);

        assertThat(facade.confirmRefund(CONFIRMATION, ADMIN)).isSameAs(response);

        InOrder order = inOrder(recovery, refundConfirmationPayment, pipeline, audit, processor, presenter);
        order.verify(recovery).prepareRefundConfirmation(2, 4, REASON, ADMIN);
        order.verify(refundConfirmationPayment).recordExternalRefund(confirmable, ManualRefundChannel.OFF_PG, null);
        order.verify(recovery).confirmRefund(2, 4, REASON, ADMIN);
        order.verify(pipeline).progress(held);
        order.verify(audit).refundConfirmed(ADMIN, 2, true);
        order.verify(processor).getDetail(2);
        order.verify(presenter).toResponse(detail, recorded);
        verify(audit, never()).refundConfirmed(ADMIN, 2, false);
        verify(refundConfirmationPayment, times(1)).recordExternalRefund(any(), any(), any());
    }

    @Test
    @DisplayName("수동 환불 확정 — 받은 근거(환불일 · 이체 확인번호)는 사유 · JWT 관리자 아이디와 함께 결제 기록 단계에만 넘기고, 클레임 결정 · 감사 호출은 지금과 같다 (#879)")
    void confirmRefundPassesEvidenceWithAuthenticatedAdmin() {
        ClaimRefundConfirmationInfo recorded = ClaimRefundConfirmationInfo.recorded(ManualRefundChannel.OFF_PG, false);
        confirmationReady(ClaimRefundConfirmationInfo.alreadyRefunded());
        UnreconciledRefundEvidence evidence = new UnreconciledRefundEvidence(ADMIN, REASON, LocalDate.of(2026, 1, 15), "SYNTH-TRANSFER-01");
        when(refundConfirmationPayment.recordExternalRefund(confirmable, ManualRefundChannel.OFF_PG, evidence)).thenReturn(recorded);
        when(presenter.toResponse(detail, recorded)).thenReturn(response);

        assertThat(facade.confirmRefund(new ClaimRefundConfirmationCommand(2, 4, REASON, ManualRefundChannel.OFF_PG, LocalDate.of(2026, 1, 15), "SYNTH-TRANSFER-01"),
            ADMIN)).isSameAs(response);

        verify(refundConfirmationPayment, times(1)).recordExternalRefund(any(), any(), any());
        verify(refundConfirmationPayment).recordExternalRefund(confirmable, ManualRefundChannel.OFF_PG, evidence);
        verify(recovery).confirmRefund(2, 4, REASON, ADMIN);
        verify(audit).refundConfirmed(ADMIN, 2, true);
    }

    @Test
    @DisplayName("수동 환불 확정 — payment 가 이미 환불(ALREADY_REFUNDED)이라고 답해도 확정하고, 그 결과를 응답에 싣는다 (#693)")
    void confirmRefundAcceptsAlreadyRefunded() {
        ClaimRefundConfirmationInfo alreadyRefunded = ClaimRefundConfirmationInfo.alreadyRefunded();
        confirmationReady(alreadyRefunded);

        assertThat(facade.confirmRefund(CONFIRMATION, ADMIN)).isSameAs(response);

        verify(recovery).confirmRefund(2, 4, REASON, ADMIN);
        verify(presenter).toResponse(detail, alreadyRefunded);
        verify(audit).refundConfirmed(ADMIN, 2, true);
    }

    @Test
    @DisplayName("수동 환불 확정 — 자격 미달(041) · 버전(037) · 없음(032) · 게이트(040)면 payment 를 부르지 않고 실패 감사 뒤 그대로 던진다 (#693)")
    void ineligibleConfirmationNeverCallsPayment() {
        for (OrderErrorCode code : List.of(OrderErrorCode.CLAIM_DECISION_NOT_ALLOWED, OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED,
            OrderErrorCode.NOT_FOUND_CLAIM, OrderErrorCode.CLAIM_RETRY_UNAVAILABLE)) {
            OrderException refused = new OrderException(code);
            doThrow(refused).when(recovery).prepareRefundConfirmation(2, 4, REASON, ADMIN);

            assertThatThrownBy(() -> facade.confirmRefund(CONFIRMATION, ADMIN)).isSameAs(refused);
        }

        verifyNoInteractions(refundConfirmationPayment);
        neverConfirmsInOrder();
        verify(audit, times(4)).refundConfirmed(ADMIN, 2, false);
        verify(audit, never()).refundConfirmed(ADMIN, 2, true);
        verify(processor, never()).getDetail(2);
    }

    @Test
    @DisplayName("수동 환불 확정 — payment 가 확정을 허락하지 않으면(062 · 063) 확정(tx2) · 재고 복원을 부르지 않고 실패 감사 뒤 그대로 던진다 (#693)")
    void unrecordedPaymentNeverConfirms() {
        when(recovery.prepareRefundConfirmation(2, 4, REASON, ADMIN)).thenReturn(confirmable);
        for (OrderErrorCode code : List.of(OrderErrorCode.REFUND_CONFIRMATION_UNVERIFIED, OrderErrorCode.REFUND_CONFIRMATION_CHECK_UNAVAILABLE)) {
            OrderException refused = new OrderException(code, "안내");
            doThrow(refused).when(refundConfirmationPayment).recordExternalRefund(confirmable, ManualRefundChannel.OFF_PG, null);

            assertThatThrownBy(() -> facade.confirmRefund(CONFIRMATION, ADMIN)).isSameAs(refused);
        }

        neverConfirmsInOrder();
        verify(audit, times(2)).refundConfirmed(ADMIN, 2, false);
        verify(audit, never()).refundConfirmed(ADMIN, 2, true);
        verify(processor, never()).getDetail(2);
    }

    @Test
    @DisplayName("수동 환불 확정 — payment 기록 뒤 확정(tx2)이 지면(잠금 · 낙관락 037 · 재판정 041) 예외를 바꾸지 않고 실패 감사 뒤 그대로 던진다 — 같은 화면으로 다시 확정하면 끝난다")
    void recordedButUnconfirmedOrderIsRethrown() {
        when(recovery.prepareRefundConfirmation(2, 4, REASON, ADMIN)).thenReturn(confirmable);
        when(refundConfirmationPayment.recordExternalRefund(confirmable, ManualRefundChannel.OFF_PG, null))
            .thenReturn(ClaimRefundConfirmationInfo.recorded(ManualRefundChannel.OFF_PG, true));
        OrderException lost = new OrderException(OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        when(recovery.confirmRefund(2, 4, REASON, ADMIN)).thenThrow(lost);

        assertThatThrownBy(() -> facade.confirmRefund(CONFIRMATION, ADMIN)).isSameAs(lost);

        verify(refundConfirmationPayment).recordExternalRefund(confirmable, ManualRefundChannel.OFF_PG, null);
        verify(pipeline, never()).progress(any());
        verify(audit).refundConfirmed(ADMIN, 2, false);
        verify(audit, never()).refundConfirmed(ADMIN, 2, true);
        verify(processor, never()).getDetail(2);
    }

    // ---- payment 기록 뒤 확정(tx2) 실패의 로그 가르기 (#693) — 다시 읽은 클레임 상태로 info · warn · error ----

    private final Logger facadeLogger = (Logger) LoggerFactory.getLogger(ClaimAdminFacade.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    @BeforeEach
    void captureFacadeLogs() {
        appender.start();
        facadeLogger.addAppender(appender);
    }

    @AfterEach
    void releaseFacadeLogs() {
        facadeLogger.detachAppender(appender);
        appender.stop();
    }

    /** payment 는 기록했고(RECORDED) tx2 는 {@code lost} 로 진다. 로그에 쓰는 결제 · 클레임 아이디를 둔다. */
    private OrderException recordedThenLost() {
        when(confirmable.id()).thenReturn(2L);
        when(confirmable.paymentId()).thenReturn(77L);
        when(recovery.prepareRefundConfirmation(2, 4, REASON, ADMIN)).thenReturn(confirmable);
        when(refundConfirmationPayment.recordExternalRefund(confirmable, ManualRefundChannel.OFF_PG, null))
            .thenReturn(ClaimRefundConfirmationInfo.recorded(ManualRefundChannel.OFF_PG, true));
        OrderException lost = new OrderException(OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        when(recovery.confirmRefund(2, 4, REASON, ADMIN)).thenThrow(lost);
        return lost;
    }

    private static Claim storedAs(Claim.Status status, boolean refundRecorded) {
        Claim stored = mock(Claim.class);
        when(stored.status()).thenReturn(status);
        when(stored.hasRecordedRefund()).thenReturn(refundRecorded);
        return stored;
    }

    /** 이 Facade 의 tx2 실패 로그 한 줄 — 레벨 · 문장 · 결제 · 클레임 아이디만, 주문 · 금액 없음. */
    private ILoggingEvent onlyUnconfirmedLog(Level level, String sentence) {
        assertThat(appender.list).hasSize(1);
        ILoggingEvent event = appender.list.getFirst();
        assertThat(event.getLevel()).isEqualTo(level);
        assertThat(event.getFormattedMessage()).contains(sentence, "claimId=2", "paymentId=77").doesNotContain("orderId").doesNotContain("amount");
        return event;
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Claim.Status.class, names = {"REFUNDED", "RESTORATION_FAILED", "COMPLETED"})
    @DisplayName("tx2 실패 뒤 클레임이 이미 환불 기록 상태면(동시 요청의 진 쪽 — 다른 요청이 먼저 확정) 갈라짐이 아니라 info 이고 원래 예외를 그대로 던진다 (#693)")
    void lostToAnotherConfirmationIsInfo(Claim.Status status) {
        OrderException lost = recordedThenLost();
        Claim stored = storedAs(status, true);
        when(recovery.findCurrent(2)).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> facade.confirmRefund(CONFIRMATION, ADMIN)).isSameAs(lost);

        assertThat(onlyUnconfirmedLog(Level.INFO, "already confirmed by another request").getFormattedMessage()).contains("status=" + status.name());
        verify(audit).refundConfirmed(ADMIN, 2, false);
    }

    @Test
    @DisplayName("tx2 실패 뒤 클레임이 여전히 환불 실패면 warn 이다 — 같은 동작을 다시 하면 payment 가 같은 기록으로 답해 수렴한다 (#693)")
    void stillRefundFailedIsWarnToRetry() {
        OrderException lost = recordedThenLost();
        Claim stored = storedAs(Claim.Status.REFUND_FAILED, false);
        when(recovery.findCurrent(2)).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> facade.confirmRefund(CONFIRMATION, ADMIN)).isSameAs(lost);

        onlyUnconfirmedLog(Level.WARN, "retry the same action to converge");
    }

    @Test
    @DisplayName("tx2 실패 뒤 클레임이 다른 결론(그 사이 커밋된 취소 거절 REJECTED)이면 영구 갈라짐 error 다 — payment 에는 외부 환불이 있는데 order 는 맞춰지지 않는다 (#693)")
    void closedOtherwiseIsErrorDivergence() {
        OrderException lost = recordedThenLost();
        Claim stored = storedAs(Claim.Status.REJECTED, false);
        when(recovery.findCurrent(2)).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> facade.confirmRefund(CONFIRMATION, ADMIN)).isSameAs(lost);

        assertThat(onlyUnconfirmedLog(Level.ERROR, "records diverged permanently").getFormattedMessage()).contains("status=REJECTED");
    }

    @Test
    @DisplayName("tx2 실패 뒤 클레임 다시 읽기마저 실패해도 원래 예외를 그대로 던지고, 상태를 모른다는 warn 만 남긴다 (#693)")
    void reloadFailureStillRethrowsOriginal() {
        OrderException lost = recordedThenLost();
        when(recovery.findCurrent(2)).thenThrow(new CannotCreateTransactionException("db down"));

        assertThatThrownBy(() -> facade.confirmRefund(CONFIRMATION, ADMIN)).isSameAs(lost);

        assertThat(onlyUnconfirmedLog(Level.WARN, "claim state unknown").getFormattedMessage()).contains("reloadError=CannotCreateTransactionException")
            .doesNotContain("db down");
        verify(audit).refundConfirmed(ADMIN, 2, false);
    }

    @Test
    @DisplayName("수동 환불 확정 — 확정은 커밋됐고 복원만 끊기면 미확정 한 번으로 세고 200(성공 감사)이다 — 스케줄러가 복원을 잇는다")
    void confirmRefundInterruptedRestorationIsCounted() {
        confirmationReady(ClaimRefundConfirmationInfo.recorded(ManualRefundChannel.OFF_PG, true));
        when(pipeline.progress(held)).thenThrow(new CannotCreateTransactionException("db down"));

        assertThat(facade.confirmRefund(CONFIRMATION, ADMIN)).isSameAs(response);

        verify(cancellation).recordAttemptFailure(held);
        verify(audit).refundConfirmed(ADMIN, 2, true);
    }

    @Test
    @DisplayName("복원 생략 종결 — 원격을 부르지 않고 성공 감사 뒤 다시 읽은 상세를 낸다")
    void completeWithoutRemoteCall() {
        detailReady();
        when(recovery.complete(2, 4, REASON, ADMIN)).thenReturn(held);

        assertThat(facade.complete(2, 4, REASON, ADMIN)).isSameAs(response);

        InOrder order = inOrder(recovery, audit, processor);
        order.verify(recovery).complete(2, 4, REASON, ADMIN);
        order.verify(audit).completed(ADMIN, 2, true);
        order.verify(processor).getDetail(2);
        verify(pipeline, never()).progress(any());
    }

    @Test
    @DisplayName("복원 생략 종결 — 거절이면 실패 감사를 한 번 남기고 그대로 던진다")
    void completeRejectionIsAudited() {
        OrderException stale = new OrderException(OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        when(recovery.complete(2, 4, REASON, ADMIN)).thenThrow(stale);

        assertThatThrownBy(() -> facade.complete(2, 4, REASON, ADMIN)).isSameAs(stale);

        verify(audit).completed(ADMIN, 2, false);
        verify(audit, never()).completed(ADMIN, 2, true);
        verify(processor, never()).getDetail(2);
    }

    // ---- 반품 승인 · 거절 (#17 B2c-2) ----

    private static final ClaimReturnApprovalCommand APPROVAL = new ClaimReturnApprovalCommand(2, 4, null, true, Money.of(3_000, CurrencyCode.KRW),
        Money.of(24_000, CurrencyCode.KRW));

    @Test
    @DisplayName("반품 승인 — 승인 커밋 직후 성공 감사를 남기고, 승인한 클레임으로 환불 · 복원(원격)을 이은 뒤 다시 읽은 상세를 낸다")
    void approveReturnAuditsOnCommitThenProgresses() {
        detailReady();
        when(returnDecision.approve(APPROVAL, ADMIN)).thenReturn(held);

        assertThat(facade.approveReturn(APPROVAL, ADMIN)).isSameAs(response);

        InOrder order = inOrder(returnDecision, audit, pipeline, processor);
        order.verify(returnDecision).approve(APPROVAL, ADMIN);
        order.verify(audit).returnApproved(ADMIN, 2, true);
        order.verify(pipeline).progress(held);
        order.verify(processor).getDetail(2);
        verify(cancellation, never()).recordAttemptFailure(any());
    }

    @Test
    @DisplayName("반품 승인 — 거절(409 · 503 · 404)이면 원격을 부르지 않고 실패 감사를 한 번 남긴 뒤 그대로 던진다")
    void approveReturnRefusalIsAudited() {
        OrderException changed = new OrderException(OrderErrorCode.RETURN_REFUND_CHANGED);
        when(returnDecision.approve(APPROVAL, ADMIN)).thenThrow(changed);

        assertThatThrownBy(() -> facade.approveReturn(APPROVAL, ADMIN)).isSameAs(changed);

        verify(pipeline, never()).progress(any());
        verify(audit).returnApproved(ADMIN, 2, false);
        verify(audit, never()).returnApproved(ADMIN, 2, true);
    }

    @Test
    @DisplayName("반품 승인 — 승인은 커밋됐고 환불이 끊기면 미확정 한 번으로 세고 200 이다 — 스케줄러가 APPROVED + lease 를 잇는다")
    void approveReturnInterruptedRefundIsCounted() {
        detailReady();
        when(returnDecision.approve(APPROVAL, ADMIN)).thenReturn(held);
        when(pipeline.progress(held)).thenThrow(new CannotCreateTransactionException("db down"));

        assertThat(facade.approveReturn(APPROVAL, ADMIN)).isSameAs(response);

        verify(cancellation).recordAttemptFailure(held);
        verify(audit).returnApproved(ADMIN, 2, true);
        verify(audit, never()).returnApproved(ADMIN, 2, false);
    }

    @Test
    @DisplayName("반품 승인 — 확정 환불 미기록(503 ORDER_036)은 세지 않고 전달한다. 승인은 이미 커밋돼 감사는 성공 하나뿐이다")
    void approveReturnUnrecordedRefundIsPropagated() {
        when(returnDecision.approve(APPROVAL, ADMIN)).thenReturn(held);
        OrderException unrecorded = new OrderException(OrderErrorCode.CANCELLATION_REFUND_RECORDING_UNAVAILABLE);
        when(pipeline.progress(held)).thenThrow(unrecorded);

        assertThatThrownBy(() -> facade.approveReturn(APPROVAL, ADMIN)).isSameAs(unrecorded);

        verify(cancellation, never()).recordAttemptFailure(any());
        verify(audit).returnApproved(ADMIN, 2, true);
        verify(audit, never()).returnApproved(ADMIN, 2, false);
    }

    @Test
    @DisplayName("반품 거절 — 원격을 부르지 않고 성공 감사 뒤 다시 읽은 상세를 내며, 거절되면 실패 감사 뒤 그대로 던진다")
    void rejectReturnWithoutRemoteCall() {
        detailReady();
        when(returnDecision.reject(2, 4, REASON, ADMIN)).thenReturn(held);

        assertThat(facade.rejectReturn(2, 4, REASON, ADMIN)).isSameAs(response);

        InOrder order = inOrder(returnDecision, audit, processor);
        order.verify(returnDecision).reject(2, 4, REASON, ADMIN);
        order.verify(audit).returnRejected(ADMIN, 2, true);
        order.verify(processor).getDetail(2);
        verify(pipeline, never()).progress(any());

        OrderException notDecidable = new OrderException(OrderErrorCode.RETURN_NOT_DECIDABLE);
        when(returnDecision.reject(2, 5, REASON, ADMIN)).thenThrow(notDecidable);
        assertThatThrownBy(() -> facade.rejectReturn(2, 5, REASON, ADMIN)).isSameAs(notDecidable);
        verify(audit).returnRejected(ADMIN, 2, false);
    }

    // ---- 결제 후 취소 거절 (#17 A4) ----

    private final Claim eligible = mock(Claim.class);

    private void rejectionReady() {
        when(eligible.id()).thenReturn(2L);
        when(cancellationRejection.prepare(2, 4)).thenReturn(eligible);
        detailReady();
    }

    /** 취소 거절은 재고 복원 · 환불 경로(파이프라인)와 처리 횟수 세기를 쓰지 않는다. */
    private void noRestorationOrRefund() {
        verify(pipeline, never()).progress(any());
        verify(cancellation, never()).recordAttemptFailure(any());
        verifyNoInteractions(recovery, returnDecision);
    }

    private void neverRecordsRejection() {
        verify(cancellationRejection, never()).reject(anyLong(), anyLong(), any(), anyLong());
    }

    @Test
    @DisplayName("취소 거절 — 자격 확인(tx1) → 무환불 판정(트랜잭션 밖) → 거절 기록(tx2) → 성공 감사 → 다시 읽은 상세 순이고 재고 복원 · 환불은 부르지 않는다")
    void rejectCancellationRunsStepsInOrder() {
        rejectionReady();

        assertThat(facade.rejectCancellation(2, 4, REASON, ADMIN)).isSameAs(response);

        InOrder order = inOrder(cancellationRejection, cancellationVoid, audit, processor);
        order.verify(cancellationRejection).prepare(2, 4);
        order.verify(cancellationVoid).confirmNoRefund(eligible);
        order.verify(cancellationRejection).reject(2, 4, REASON, ADMIN);
        order.verify(audit).cancellationRejected(ADMIN, 2, true);
        order.verify(processor).getDetail(2);
        verify(audit, never()).cancellationRejected(ADMIN, 2, false);
        noRestorationOrRefund();
    }

    @Test
    @DisplayName("취소 거절 — 자격 미달(041) · 버전(037) · 없음(032)이면 무환불 판정을 부르지 않고 실패 감사 뒤 그대로 던진다")
    void ineligibleRejectionNeverCallsVoid() {
        for (OrderErrorCode code : List.of(OrderErrorCode.CLAIM_DECISION_NOT_ALLOWED, OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED,
            OrderErrorCode.NOT_FOUND_CLAIM)) {
            OrderException refused = new OrderException(code);
            doThrow(refused).when(cancellationRejection).prepare(2, 4);

            assertThatThrownBy(() -> facade.rejectCancellation(2, 4, REASON, ADMIN)).isSameAs(refused);
        }

        verify(cancellationVoid, never()).confirmNoRefund(any());
        neverRecordsRejection();
        verify(audit, times(3)).cancellationRejected(ADMIN, 2, false);
        verify(audit, never()).cancellationRejected(ADMIN, 2, true);
        verify(processor, never()).getDetail(2);
        noRestorationOrRefund();
    }

    @Test
    @DisplayName("취소 거절 — 무환불 확정이 아니면(052 · 053 · 054) 거절 기록(tx2)을 부르지 않고 실패 감사 뒤 그대로 던진다")
    void unconfirmedNoRefundNeverRecordsRejection() {
        rejectionReady();
        for (OrderErrorCode code : List.of(OrderErrorCode.CANCELLATION_REJECTION_REFUND_FOUND, OrderErrorCode.CANCELLATION_REJECTION_UNVERIFIED,
            OrderErrorCode.CANCELLATION_REJECTION_CHECK_UNAVAILABLE)) {
            OrderException refused = new OrderException(code);
            doThrow(refused).when(cancellationVoid).confirmNoRefund(eligible);

            assertThatThrownBy(() -> facade.rejectCancellation(2, 4, REASON, ADMIN)).isSameAs(refused);
        }

        neverRecordsRejection();
        verify(audit, times(3)).cancellationRejected(ADMIN, 2, false);
        verify(audit, never()).cancellationRejected(ADMIN, 2, true);
        noRestorationOrRefund();
    }

    @Test
    @DisplayName("취소 거절 — 봉인 뒤 거절 기록(tx2)이 지면(잠금 · 낙관락 037) 예외를 바꾸지 않고 실패 감사 뒤 그대로 던진다 — 같은 화면으로 다시 거절하면 끝난다")
    void sealedButUnrecordedRejectionIsRethrown() {
        rejectionReady();
        OrderException lost = new OrderException(OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        when(cancellationRejection.reject(2, 4, REASON, ADMIN)).thenThrow(lost);

        assertThatThrownBy(() -> facade.rejectCancellation(2, 4, REASON, ADMIN)).isSameAs(lost);

        verify(cancellationVoid).confirmNoRefund(eligible);
        verify(audit).cancellationRejected(ADMIN, 2, false);
        verify(audit, never()).cancellationRejected(ADMIN, 2, true);
        verify(processor, never()).getDetail(2);
        noRestorationOrRefund();
    }

    // ---- '환불 없음' 수동 확정 (#795) ----

    /** 앞뒤 공백을 일부러 넣는다 — Facade 가 다듬지 않고 봉인 · 거절 기록에 같은 문자열을 넘기는지 본다. */
    private static final String MEMO = " 결제사 관리자 화면에서 환불 내역 없음 확인 ";
    private static final ClaimNoRefundConfirmationCommand NO_REFUND = new ClaimNoRefundConfirmationCommand(2, 4, MEMO, ManualNoRefundSource.PG_CONSOLE);

    /** 수동 확정은 일반 거절의 무환불 판정(void)을 부르지 않는다. 재고 복원 · 환불 경로와 처리 횟수 세기도 쓰지 않는다. */
    private void neitherVoidNorRestoration() {
        verifyNoInteractions(cancellationVoid);
        noRestorationOrRefund();
        verify(audit, never()).cancellationRejected(anyLong(), anyLong(), anyBoolean());
    }

    @Test
    @DisplayName("수동 확정 — 플래그 확인 → 자격 확인(tx1) → 수동 봉인(트랜잭션 밖) → 거절 기록(tx2) → 성공 감사 → 다시 읽은 상세 순이고, 메모는 그대로 봉인 · 거절 사유에 간다")
    void confirmNoRefundManuallyRunsStepsInOrder() {
        rejectionReady();

        assertThat(facade.confirmNoRefundManually(NO_REFUND, ADMIN)).isSameAs(response);

        InOrder order = inOrder(manualNoRefund, cancellationRejection, audit, processor);
        order.verify(manualNoRefund).requireEnabled();
        order.verify(cancellationRejection).prepare(2, 4);
        order.verify(manualNoRefund).confirm(eligible, ADMIN, ManualNoRefundSource.PG_CONSOLE, MEMO);
        order.verify(cancellationRejection).reject(2, 4, MEMO, ADMIN);
        order.verify(audit).noRefundConfirmed(ADMIN, 2, true);
        order.verify(processor).getDetail(2);
        verify(audit, never()).noRefundConfirmed(ADMIN, 2, false);
        neitherVoidNorRestoration();
    }

    @Test
    @DisplayName("수동 확정 — 플래그가 꺼져 있으면(503 ORDER_081) 자격 확인 · 봉인 · 거절 기록을 부르지 않고 실패 감사 뒤 그대로 던진다")
    void disabledNoRefundConfirmationTouchesNothing() {
        OrderException disabled = new OrderException(OrderErrorCode.NO_REFUND_CONFIRMATION_DISABLED);
        doThrow(disabled).when(manualNoRefund).requireEnabled();

        assertThatThrownBy(() -> facade.confirmNoRefundManually(NO_REFUND, ADMIN)).isSameAs(disabled);

        verifyNoInteractions(cancellationRejection);
        verify(manualNoRefund, never()).confirm(any(), anyLong(), any(), any());
        verify(audit).noRefundConfirmed(ADMIN, 2, false);
        verify(audit, never()).noRefundConfirmed(ADMIN, 2, true);
        verify(processor, never()).getDetail(2);
        neitherVoidNorRestoration();
    }

    @Test
    @DisplayName("수동 확정 — 자격 미달(041) · 버전(037) · 없음(032)이면 봉인을 부르지 않고 실패 감사 뒤 그대로 던진다")
    void ineligibleNoRefundConfirmationNeverSeals() {
        for (OrderErrorCode code : List.of(OrderErrorCode.CLAIM_DECISION_NOT_ALLOWED, OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED,
            OrderErrorCode.NOT_FOUND_CLAIM)) {
            OrderException refused = new OrderException(code);
            doThrow(refused).when(cancellationRejection).prepare(2, 4);

            assertThatThrownBy(() -> facade.confirmNoRefundManually(NO_REFUND, ADMIN)).isSameAs(refused);
        }

        verify(manualNoRefund, never()).confirm(any(), anyLong(), any(), any());
        neverRecordsRejection();
        verify(audit, times(3)).noRefundConfirmed(ADMIN, 2, false);
        verify(audit, never()).noRefundConfirmed(ADMIN, 2, true);
        neitherVoidNorRestoration();
    }

    @Test
    @DisplayName("수동 확정 — 봉인이 확정되지 않으면(052 · 079 · 080) 거절 기록(tx2)을 부르지 않고 실패 감사 뒤 그대로 던진다")
    void unsealedNoRefundConfirmationNeverRecordsRejection() {
        rejectionReady();
        for (OrderErrorCode code : List.of(OrderErrorCode.CANCELLATION_REJECTION_REFUND_FOUND, OrderErrorCode.NO_REFUND_CONFIRMATION_UNVERIFIED,
            OrderErrorCode.NO_REFUND_CONFIRMATION_CHECK_UNAVAILABLE)) {
            OrderException refused = new OrderException(code, "안내");
            doThrow(refused).when(manualNoRefund).confirm(eligible, ADMIN, ManualNoRefundSource.PG_CONSOLE, MEMO);

            assertThatThrownBy(() -> facade.confirmNoRefundManually(NO_REFUND, ADMIN)).isSameAs(refused);
        }

        neverRecordsRejection();
        verify(audit, times(3)).noRefundConfirmed(ADMIN, 2, false);
        verify(audit, never()).noRefundConfirmed(ADMIN, 2, true);
        verify(processor, never()).getDetail(2);
        neitherVoidNorRestoration();
    }

    @Test
    @DisplayName("수동 확정 — 봉인 뒤 거절 기록(tx2)이 지면(037) 예외를 바꾸지 않고 warn(아이디만, 메모 없음) · 실패 감사 뒤 그대로 던진다 — 같은 메모로 다시 하면 끝난다")
    void sealedButUnrecordedNoRefundConfirmationIsRethrown() {
        rejectionReady();
        when(eligible.orderId()).thenReturn(1L);
        when(eligible.paymentId()).thenReturn(77L);
        OrderException lost = new OrderException(OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED);
        when(cancellationRejection.reject(2, 4, MEMO, ADMIN)).thenThrow(lost);

        assertThatThrownBy(() -> facade.confirmNoRefundManually(NO_REFUND, ADMIN)).isSameAs(lost);

        verify(manualNoRefund).confirm(eligible, ADMIN, ManualNoRefundSource.PG_CONSOLE, MEMO);
        assertThat(appender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).contains("sealed in payment but rejection not recorded", "claimId=2", "paymentId=77")
                .doesNotContain("결제사 관리자 화면");
        });
        verify(audit).noRefundConfirmed(ADMIN, 2, false);
        verify(audit, never()).noRefundConfirmed(ADMIN, 2, true);
        verify(processor, never()).getDetail(2);
        neitherVoidNorRestoration();
    }

    // ---- 주문 정리 (#695 PR-3) ----

    private static final ClaimOrderSettlementCommand SETTLEMENT = new ClaimOrderSettlementCommand(2, 4, OrderStatus.PAID, Action.CANCEL_ORDER, REASON);

    private void settles(Claim.Status status) {
        when(held.status()).thenReturn(status);
        when(orderSettlement.settle(2, 4, OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN)).thenReturn(held);
        detailReady();
    }

    @Test
    @DisplayName("주문 정리 미리보기 — 잠그지 않는 판정을 그대로 옮기고 성공 감사를 남긴다. 원격 · 저장을 부르지 않는다 (#695 PR-3)")
    void previewOrderSettlementIsAudited() {
        ClaimOrderSettlementPreviewInfo preview = mock(ClaimOrderSettlementPreviewInfo.class);
        ClaimOrderSettlementPreviewResponse previewResponse = mock(ClaimOrderSettlementPreviewResponse.class);
        when(orderSettlement.preview(2)).thenReturn(preview);
        when(presenter.toOrderSettlementPreviewResponse(preview)).thenReturn(previewResponse);

        assertThat(facade.previewOrderSettlement(2, ADMIN)).isSameAs(previewResponse);

        verify(audit).orderSettlementViewed(ADMIN, 2, true);
        verify(orderSettlement, never()).settle(anyLong(), anyLong(), any(), any(), any(), anyLong());
        verifyNoInteractions(pipeline, cancellation, refundConfirmationPayment, cancellationVoid);
    }

    @Test
    @DisplayName("주문 정리 미리보기 — 없는 클레임(404)이면 실패 감사 뒤 그대로 던진다 (#695 PR-3)")
    void previewOrderSettlementFailureIsAudited() {
        OrderException missing = new OrderException(OrderErrorCode.NOT_FOUND_CLAIM);
        when(orderSettlement.preview(2)).thenThrow(missing);

        assertThatThrownBy(() -> facade.previewOrderSettlement(2, ADMIN)).isSameAs(missing);

        verify(audit).orderSettlementViewed(ADMIN, 2, false);
        verify(audit, never()).orderSettlementViewed(ADMIN, 2, true);
        verify(presenter, never()).toOrderSettlementPreviewResponse(any());
    }

    @Test
    @DisplayName("주문 정리 — 정리(tx) → 성공 감사 → REFUNDED 면 재고 복원(파이프라인) 1회 → 다시 읽은 상세 순이다. 결제 취소 · payment 기록을 부르지 않는다 (#695 PR-3)")
    void settleOrderRestoresStockWhenRefunded() {
        settles(Claim.Status.REFUNDED);

        assertThat(facade.settleOrder(SETTLEMENT, ADMIN)).isSameAs(response);

        InOrder order = inOrder(orderSettlement, audit, pipeline, processor, presenter);
        order.verify(orderSettlement).settle(2, 4, OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN);
        order.verify(audit).orderSettled(ADMIN, 2, true);
        order.verify(pipeline).progress(held);
        order.verify(processor).getDetail(2);
        order.verify(presenter).toResponse(detail);
        verify(pipeline, times(1)).progress(any());
        verify(audit, never()).orderSettled(ADMIN, 2, false);
        verifyNoInteractions(refundConfirmationPayment, cancellationVoid, recovery);
        verify(cancellation, never()).recordAttemptFailure(any());
    }

    @Test
    @DisplayName("주문 정리 — 출고 뒤 종결(COMPLETED)은 재고 복원을 부르지 않는다 — 출고된 주문의 재고를 되돌리지 않는다 (#695 PR-3)")
    void settleOrderNeverRestoresWhenCompleted() {
        settles(Claim.Status.COMPLETED);

        assertThat(facade.settleOrder(SETTLEMENT, ADMIN)).isSameAs(response);

        verify(audit).orderSettled(ADMIN, 2, true);
        verify(pipeline, never()).progress(any());
        verify(processor).getDetail(2);
    }

    @Test
    @DisplayName("주문 정리 — 재고로 되돌리지 않는 반품(restock=false, 같은 커밋에서 COMPLETED)은 재고 복원을 부르지 않는다 (#695 PR-4)")
    void settleReturnWithoutRestockNeverRestores() {
        ClaimOrderSettlementCommand returnSettlement = new ClaimOrderSettlementCommand(2, 4, OrderStatus.DELIVERED, Action.COMPLETE_RETURN, REASON);
        when(held.status()).thenReturn(Claim.Status.COMPLETED);
        when(held.type()).thenReturn(Claim.Type.RETURN);
        when(orderSettlement.settle(2, 4, OrderStatus.DELIVERED, Action.COMPLETE_RETURN, REASON, ADMIN)).thenReturn(held);
        detailReady();

        assertThat(facade.settleOrder(returnSettlement, ADMIN)).isSameAs(response);

        verify(audit).orderSettled(ADMIN, 2, true);
        verify(pipeline, never()).progress(any());
        verify(processor).getDetail(2);
        verifyNoInteractions(refundConfirmationPayment, cancellationVoid, recovery);
    }

    @Test
    @DisplayName("주문 정리 — 정리가 거절되면(409 · 503 · 404) 재고 복원 · 상세 읽기 없이 실패 감사 뒤 그대로 던진다 (#695 PR-3)")
    void settleOrderFailureIsAuditedAndRethrown() {
        for (OrderErrorCode code : List.of(OrderErrorCode.CLAIM_ORDER_SETTLEMENT_ACTION_CHANGED, OrderErrorCode.CLAIM_ORDER_SETTLEMENT_UNAVAILABLE,
            OrderErrorCode.NOT_FOUND_CLAIM)) {
            OrderException refused = new OrderException(code);
            doThrow(refused).when(orderSettlement).settle(2, 4, OrderStatus.PAID, Action.CANCEL_ORDER, REASON, ADMIN);

            assertThatThrownBy(() -> facade.settleOrder(SETTLEMENT, ADMIN)).isSameAs(refused);
        }

        verify(audit, times(3)).orderSettled(ADMIN, 2, false);
        verify(audit, never()).orderSettled(ADMIN, 2, true);
        verify(pipeline, never()).progress(any());
        verify(processor, never()).getDetail(2);
    }

    @Test
    @DisplayName("주문 정리 — 커밋 뒤 재고 복원이 끊기면 미확정 한 번으로 세고 현재 상세 200 이다(클레임은 REFUNDED + lease, 스케줄러가 잇는다) (#695 PR-3)")
    void settleOrderInterruptedRestorationIsCounted() {
        settles(Claim.Status.REFUNDED);
        when(pipeline.progress(held)).thenThrow(new CannotCreateTransactionException("db down"));

        assertThat(facade.settleOrder(SETTLEMENT, ADMIN)).isSameAs(response);

        verify(cancellation).recordAttemptFailure(held);
        verify(audit).orderSettled(ADMIN, 2, true);
        verify(audit, never()).orderSettled(ADMIN, 2, false);
    }

    @Test
    @DisplayName("주문 정리 — (방어) 커밋 뒤 단계의 기록 미확정(503 ORDER_036)만 그대로 전달한다. REFUNDED 는 실제로 환불 기록 단계를 지나지 않는다. "
        + "정리는 이미 커밋돼 성공 감사는 남아 있다 (#695 PR-3)")
    void settleOrderPropagatesOnlyUnrecordedRefund() {
        settles(Claim.Status.REFUNDED);
        OrderException unrecorded = new OrderException(OrderErrorCode.CANCELLATION_REFUND_RECORDING_UNAVAILABLE);
        when(pipeline.progress(held)).thenThrow(unrecorded);

        assertThatThrownBy(() -> facade.settleOrder(SETTLEMENT, ADMIN)).isSameAs(unrecorded);

        verify(audit).orderSettled(ADMIN, 2, true);
        verify(audit, never()).orderSettled(ADMIN, 2, false);
        verify(cancellation, never()).recordAttemptFailure(any());
        verify(processor, never()).getDetail(2);
    }
}
