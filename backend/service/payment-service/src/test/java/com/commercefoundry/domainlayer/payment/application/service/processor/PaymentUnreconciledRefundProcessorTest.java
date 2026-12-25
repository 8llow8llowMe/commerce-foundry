package com.commercefoundry.domainlayer.payment.application.service.processor;

import static com.commercefoundry.domainlayer.payment.support.PaymentFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.returnsFirstArg;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.response.PaymentCancelExternalRefundResponse;
import com.commercefoundry.domainlayer.payment.adapter.in.internal.presenter.PaymentInternalPresenter;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentErrorCode;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentException;
import com.commercefoundry.domainlayer.payment.application.info.PaymentCancelExternalRefundInfo;
import com.commercefoundry.domainlayer.payment.application.info.PaymentCancelExternalRefundInfo.Channel;
import com.commercefoundry.domainlayer.payment.application.info.PaymentCancelExternalRefundInfo.Reason;
import com.commercefoundry.domainlayer.payment.application.port.out.ManualNoRefundEvidenceStore;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentCancelPersistencePort;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentGatewayPort;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentRepositoryPort;
import com.commercefoundry.domainlayer.payment.application.port.out.UnreconciledRefundEvidenceStore;
import com.commercefoundry.domainlayer.payment.application.port.out.query.PgRetentionQueryResult;
import com.commercefoundry.domainlayer.payment.application.service.PaymentCancellationExternalRefundFacade;
import com.commercefoundry.domainlayer.payment.domain.model.ManualNoRefundEvidence;
import com.commercefoundry.domainlayer.payment.domain.model.Payment;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentApproval;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel.Status;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentMethod;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentStatus;
import com.commercefoundry.domainlayer.payment.domain.model.UnreconciledRefundEvidence;
import com.commercefoundry.domainlayer.payment.domain.model.UnreconciledRefundEvidence.Statement;
import com.commercefoundry.global.properties.PaymentCancelExternalRefundProperties;
import com.commercefoundry.global.properties.PaymentCancelVoidProperties;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;

/** 결제사 대조 없는 환불 기록(#879)의 판정 순서 · 환불일 경계 · 재요청. Facade 와 두 Processor 를 실제로 엮고 포트만 가짜로 둔다. */
@ExtendWith(OutputCaptureExtension.class)
class PaymentUnreconciledRefundProcessorTest {

    private static final Instant NOW = Instant.parse("2026-11-13T05:00:00Z");
    private static final Duration STALE = Duration.ofDays(14).plusHours(1);
    private static final long CLAIM = 42;
    private static final long AMOUNT = 10_000;
    private static final Statement EVIDENCE = new Statement(71, "합성 환불 사유", LocalDate.of(2026, 11, 2), "TEST-0001");

    private final PaymentCancelPersistencePort cancelPort = mock(PaymentCancelPersistencePort.class);
    private final PaymentRepositoryPort paymentPort = mock(PaymentRepositoryPort.class);
    private final PaymentGatewayPort gatewayPort = mock(PaymentGatewayPort.class);
    private final ManualNoRefundEvidenceStore noRefundEvidence = mock(ManualNoRefundEvidenceStore.class);
    private final UnreconciledRefundEvidenceStore evidenceStore = mock(UnreconciledRefundEvidenceStore.class);
    /** 카드가 아니라 가상계좌라 PG 잔액으로 대조할 수 없다. */
    private final Payment payment = virtualAccount();

    private static Payment virtualAccount() {
        return inProgress().approve(new PaymentApproval(PAYMENT_KEY, PaymentMethod.VIRTUAL_ACCOUNT, null, APPROVED_AT, "DONE", krw(129_000), null));
    }

    private PaymentCancellationExternalRefundFacade facade(Instant now) {
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        var processor = new PaymentCancelExternalRefundProcessor(cancelPort, paymentPort, evidenceStore,
            new PaymentCancelVoidProperties(Duration.ofSeconds(60)), new PaymentCancelExternalRefundProperties(null), clock);
        return new PaymentCancellationExternalRefundFacade(processor,
            new PaymentUnreconciledRefundProcessor(processor, cancelPort, noRefundEvidence, evidenceStore, clock),
            new PaymentGatewayProcessor(gatewayPort), new PaymentInternalPresenter());
    }

    private void ledger(Payment locked, PaymentCancel claim, PaymentCancel... others) {
        given(cancelPort.lockPayment(locked.id())).willReturn(Optional.of(locked));
        given(cancelPort.findByClaimId(CLAIM)).willReturn(Optional.ofNullable(claim));
        var all = new java.util.ArrayList<>(List.of(others));
        if (claim != null) {
            all.add(claim);
        }
        given(cancelPort.findByPaymentId(locked.id())).willReturn(all);
        given(paymentPort.save(any())).willAnswer(returnsFirstArg());
    }

    private static PaymentCancel row(long claimId, Status status, Instant at) {
        return new PaymentCancel(claimId, PAYMENT_ID, krw(AMOUNT), status, at, at);
    }

    private PaymentCancelExternalRefundResponse call(Channel channel, Statement evidence) {
        return call(NOW, AMOUNT, channel, evidence);
    }

    private PaymentCancelExternalRefundResponse call(Instant now, long amount, Channel channel, Statement evidence) {
        return facade(now).recordExternalRefund(PAYMENT_ID, ORDER_ID, CLAIM, amount, CurrencyCode.KRW, channel, evidence);
    }

    private void assertUnconfirmedWithoutWrite(PaymentCancelExternalRefundResponse result, Reason reason) {
        assertThat(result.outcome()).isEqualTo("UNCONFIRMED");
        assertThat(result.reason()).isEqualTo(reason.name());
        assertThat(result.channel()).isNull();
        assertThat(result.pgReconciled()).isNull();
        assertNoWrite();
    }

    private static List<String> logLines(CapturedOutput output, String message) {
        return output.getAll().lines().filter(line -> line.contains(message)).toList();
    }

    private void assertNoWrite() {
        verify(cancelPort, never()).recordExternalRefund(any());
        verify(cancelPort, never()).save(any());
        verify(evidenceStore, never()).insert(any());
        verify(paymentPort, never()).save(any());
    }

    @Test
    @DisplayName("행이 없으면 원장 행 다음에 근거 행을 넣고 결제 상태 · PG 는 건드리지 않는다. 로그에는 근거 원문이 없다")
    void recordsLedgerThenEvidenceWithoutPg(CapturedOutput output) {
        ledger(payment, null);

        PaymentCancelExternalRefundResponse result = call(Channel.OFF_PG, EVIDENCE);

        assertThat(result.outcome()).isEqualTo("RECORDED");
        assertThat(result.reason()).isEqualTo("UNRECONCILED_EVIDENCE");
        assertThat(result.channel()).isEqualTo("OFF_PG");
        assertThat(result.pgReconciled()).isFalse();
        assertThat(result.paymentStatus().code()).isEqualTo("DONE");
        assertThat(result.refundedAmount().amount()).isEqualTo(10_000);
        assertThat(result.retainedAmount().amount()).isEqualTo(119_000);
        var order = inOrder(cancelPort, evidenceStore);
        order.verify(cancelPort).recordExternalRefund(new PaymentCancel(CLAIM, PAYMENT_ID, krw(AMOUNT), Status.OFF_PG_REFUNDED));
        order.verify(evidenceStore).insert(new UnreconciledRefundEvidence(CLAIM, PAYMENT_ID, EVIDENCE, NOW));
        verify(paymentPort, never()).save(any());
        verifyNoInteractions(gatewayPort);
        assertThat(output.getAll()).contains("without PG reconciliation", "claimId=42").doesNotContain("합성 환불 사유", "TEST-0001", "2026-11-02", "10000");
    }

    @ParameterizedTest
    @EnumSource(value = Status.class, names = {"PENDING", "REJECTED"})
    @DisplayName("14일 + 여유가 지난 PENDING · 유예가 지난 REJECTED 는 그 행을 OFF_PG_REFUNDED 로 옮긴다. 결과를 모르는 PENDING 을 옮길 때만 WARN 이다")
    void settledRowIsMoved(Status from, CapturedOutput output) {
        PaymentCancel existing = row(CLAIM, from, NOW.minus(STALE));
        ledger(payment, existing);

        assertThat(call(Channel.OFF_PG, EVIDENCE).reason()).isEqualTo("UNRECONCILED_EVIDENCE");

        verify(cancelPort).recordExternalRefund(existing.externallyRefunded(Status.OFF_PG_REFUNDED));
        verify(evidenceStore).insert(any());
        verifyNoInteractions(gatewayPort);
        boolean unconfirmedCancel = from == Status.PENDING;
        assertThat(logLines(output, "external refund recorded without PG reconciliation")).singleElement().asString()
            .contains(unconfirmedCancel ? "WARN" : "INFO", "paymentId=" + PAYMENT_ID, "claimId=" + CLAIM, "previousClaimStatus=" + from);
        assertThat(output.getAll().contains("code=PAYMENT_EXTERNAL_REFUND_UNRECONCILED_PENDING")).isEqualTo(unconfirmedCancel);
        assertThat(output.getAll()).doesNotContain("합성 환불 사유", "TEST-0001", "2026-11-02");
    }

    @Test
    @DisplayName("근거가 없으면 지금처럼 PG_CHECK_UNSUPPORTED 이고 쓰지 않는다")
    void withoutEvidenceStaysUnsupported() {
        ledger(payment, null);
        given(gatewayPort.inquireRetention(any(), any())).willReturn(PgRetentionQueryResult.unsupported());

        assertUnconfirmedWithoutWrite(call(Channel.OFF_PG, null), Reason.PG_CHECK_UNSUPPORTED);
        verifyNoInteractions(noRefundEvidence);
    }

    @Test
    @DisplayName("대조 불가 결제라도 채널이 PG 면 근거를 쓰지 않고 PG_CHECK_UNSUPPORTED 다")
    void pgChannelIgnoresEvidence() {
        ledger(payment, null);
        given(gatewayPort.inquireRetention(any(), any())).willReturn(PgRetentionQueryResult.unsupported());

        assertUnconfirmedWithoutWrite(call(Channel.PG, EVIDENCE), Reason.PG_CHECK_UNSUPPORTED);
    }

    @Test
    @DisplayName("대조할 수 있는 결제는 근거가 있어도 PG 검증을 받는다 — 맞으면 대조된 기록이고 근거를 남기지 않는다")
    void reconcilablePaymentStillGoesThroughPg() {
        ledger(done(), null);
        given(gatewayPort.inquireRetention(any(), any())).willReturn(PgRetentionQueryResult.mismatched(krw(119_000)));
        assertUnconfirmedWithoutWrite(call(Channel.OFF_PG, EVIDENCE), Reason.PG_LEDGER_MISMATCH);

        given(gatewayPort.inquireRetention(any(), any())).willReturn(PgRetentionQueryResult.matched(krw(129_000)));
        PaymentCancelExternalRefundResponse verified = call(Channel.OFF_PG, EVIDENCE);

        assertThat(verified.reason()).isEqualTo("PG_VERIFIED");
        assertThat(verified.pgReconciled()).isTrue();
        verify(cancelPort).recordExternalRefund(any());
        verify(evidenceStore, never()).insert(any());
    }

    @Test
    @DisplayName("이미 기록된 claimId — 환불일 · 확인번호가 같거나 근거가 없으면 기록됨 · 대조 없음, 다르면 EVIDENCE_CONFLICT 다")
    void replays(CapturedOutput output) {
        ledger(payment, row(CLAIM, Status.OFF_PG_REFUNDED, NOW));
        given(evidenceStore.find(CLAIM)).willReturn(Optional.of(new UnreconciledRefundEvidence(CLAIM, PAYMENT_ID, EVIDENCE, NOW)));

        for (Statement same : new Statement[] {null, EVIDENCE, new Statement(72, "다른 사유", EVIDENCE.refundedOn(), EVIDENCE.transferReference())}) {
            PaymentCancelExternalRefundResponse replay = call(Channel.OFF_PG, same);
            assertThat(replay.outcome()).isEqualTo("RECORDED");
            assertThat(replay.reason()).isEqualTo("CLAIM_ALREADY_RECORDED");
            assertThat(replay.pgReconciled()).isFalse();
        }
        for (Statement other : new Statement[] {new Statement(71, "합성 환불 사유", LocalDate.of(2026, 11, 3), "TEST-0001"),
            new Statement(71, "합성 환불 사유", LocalDate.of(2026, 11, 2), "TEST-0002")}) {
            assertUnconfirmedWithoutWrite(call(Channel.OFF_PG, other), Reason.EVIDENCE_CONFLICT);
        }
        verifyNoInteractions(gatewayPort);
        assertThat(logLines(output, "external refund evidence differs from the recorded one")).hasSize(2)
            .allSatisfy(line -> assertThat(line).contains("WARN", "code=PAYMENT_EXTERNAL_REFUND_EVIDENCE_CONFLICT", "paymentId=" + PAYMENT_ID, "claimId=" + CLAIM));
        assertThat(output.getAll()).doesNotContain("합성 환불 사유", "다른 사유", "TEST-000", "2026-11-0");
    }

    @Test
    @DisplayName("PG 로 확인하고 기록한 claimId 는 근거가 와도 기록됨 · 대조함이다")
    void replayOfReconciledRecord() {
        ledger(payment, row(CLAIM, Status.OFF_PG_REFUNDED, NOW));

        PaymentCancelExternalRefundResponse replay = call(Channel.OFF_PG, EVIDENCE);

        assertThat(replay.reason()).isEqualTo("CLAIM_ALREADY_RECORDED");
        assertThat(replay.pgReconciled()).isTrue();
        assertNoWrite();
    }

    @ParameterizedTest(name = "{0} {1} → {2}")
    @CsvSource({
        "42, PENDING, CLAIM_REFUND_PENDING", "42, REJECTED, REJECTION_SETTLING", "42, VOIDED, CLAIM_VOIDED",
        "43, PENDING, OTHER_CANCEL_PENDING", "43, REJECTED, OTHER_CANCEL_PENDING"
    })
    @DisplayName("공용 판정이 먼저다 — 진행 중 · 유예 · 봉인 · 다른 미정착 취소는 근거가 있어도 그대로 미확정이다")
    void sharedRefusalsComeFirst(long claimId, Status status, Reason reason) {
        PaymentCancel fresh = row(claimId, status, NOW);
        if (claimId == CLAIM) {
            ledger(payment, fresh);
        } else {
            ledger(payment, null, fresh);
        }

        assertUnconfirmedWithoutWrite(call(Channel.OFF_PG, EVIDENCE), reason);
        verifyNoInteractions(gatewayPort, noRefundEvidence);
    }

    @Test
    @DisplayName("금액은 결제액 − 환불 합계까지다 — 같으면 기록하고 1원이라도 넘으면 RETAINED_SHORT 다")
    void amountIsCappedByRetained() {
        PaymentCancel earlier = new PaymentCancel(41, PAYMENT_ID, krw(100_000), Status.OFF_PG_REFUNDED, NOW, NOW);
        ledger(payment, null, earlier);

        assertUnconfirmedWithoutWrite(call(NOW, 29_001, Channel.OFF_PG, EVIDENCE), Reason.RETAINED_SHORT);

        PaymentCancelExternalRefundResponse all = call(NOW, 29_000, Channel.OFF_PG, EVIDENCE);
        assertThat(all.reason()).isEqualTo("UNRECONCILED_EVIDENCE");
        assertThat(all.retainedAmount().amount()).isZero();
    }

    @Test
    @DisplayName("수동 무환불 봉인(#795) 근거가 있으면 행이 정착한 REJECTED 여도 CLAIM_VOIDED 다")
    void manualNoRefundEvidenceWins() {
        ledger(payment, row(CLAIM, Status.REJECTED, NOW.minus(STALE)));
        given(noRefundEvidence.find(CLAIM)).willReturn(Optional.of(
            new ManualNoRefundEvidence(CLAIM, PAYMENT_ID, 71, ManualNoRefundEvidence.Source.PG_CONSOLE, "합성 확인 메모", NOW)));

        assertUnconfirmedWithoutWrite(call(Channel.OFF_PG, EVIDENCE), Reason.CLAIM_VOIDED);
    }

    @Test
    @DisplayName("결제 상태가 원장과 다르거나 외부 환불이 아닌 행에 근거가 이미 있으면 LOCAL_LEDGER_MISMATCH 다")
    void inconsistentLedger() {
        ledger(payment, null, row(43, Status.SUCCEEDED, NOW.minus(STALE)));
        assertUnconfirmedWithoutWrite(call(Channel.OFF_PG, EVIDENCE), Reason.LOCAL_LEDGER_MISMATCH);

        ledger(payment.recordCancellation(krw(AMOUNT)), null);
        assertUnconfirmedWithoutWrite(call(Channel.OFF_PG, EVIDENCE), Reason.LOCAL_LEDGER_MISMATCH);

        ledger(payment, null);
        given(evidenceStore.find(CLAIM)).willReturn(Optional.of(new UnreconciledRefundEvidence(CLAIM, PAYMENT_ID, EVIDENCE, NOW)));
        assertUnconfirmedWithoutWrite(call(Channel.OFF_PG, EVIDENCE), Reason.LOCAL_LEDGER_MISMATCH);
    }

    @Test
    @DisplayName("환불 합계가 이미 결제액을 넘은 원장은 미확정 판정이 아니라 오류로 끝나고 쓰지 않는다 — 근거가 없어도 같다")
    void overRefundedLedgerFails() {
        ledger(payment, null, row(43, Status.OFF_PG_REFUNDED, NOW.minus(STALE)),
            new PaymentCancel(44, PAYMENT_ID, krw(119_001), Status.OFF_PG_REFUNDED, NOW.minus(STALE), NOW.minus(STALE)));

        assertThatThrownBy(() -> call(Channel.OFF_PG, EVIDENCE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> call(Channel.OFF_PG, null)).isInstanceOf(IllegalArgumentException.class);

        assertNoWrite();
        verifyNoInteractions(gatewayPort);
    }

    @Test
    @DisplayName("결제키가 없는 결제는 승인 상태일 수 없어 근거가 있어도 PAYMENT_STATE_UNSUPPORTED 다")
    void paymentWithoutKeyIsNeverApproved() {
        Payment keyless = ready();
        assertThat(keyless.paymentKey()).isNull();
        assertThat(keyless.supportsPgRetentionInquiry()).isFalse();
        ledger(keyless, null);

        assertUnconfirmedWithoutWrite(call(Channel.OFF_PG, EVIDENCE), Reason.PAYMENT_STATE_UNSUPPORTED);

        assertThatThrownBy(() -> new Payment(payment.id(), payment.orderId(), payment.memberId(), payment.pgOrderId(), payment.gateway(), payment.amount(),
            payment.orderName(), payment.status(), null, payment.method(), null, payment.pgStatus(), null, payment.approvedAt(), null, null, null, false, null,
            null, null, null, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest(name = "승인 {0} · 지금 {1} · 환불일 {2} → {3}")
    @CsvSource({
        // 상한 — 날짜가 가장 앞선 UTC+14 의 오늘까지
        "2026-10-21T01:00:03Z, 2026-11-13T09:59:59Z, 2026-11-13, true",
        "2026-10-21T01:00:03Z, 2026-11-13T09:59:59Z, 2026-11-14, false",
        "2026-10-21T01:00:03Z, 2026-11-13T10:00:00Z, 2026-11-14, true",
        // 하한 — 날짜가 가장 뒤진 UTC−12 의 승인일부터
        "2026-10-21T11:59:59Z, 2026-11-13T05:00:00Z, 2026-10-20, true",
        "2026-10-21T11:59:59Z, 2026-11-13T05:00:00Z, 2026-10-19, false",
        "2026-10-21T12:00:00Z, 2026-11-13T05:00:00Z, 2026-10-20, false",
        "2026-10-21T12:00:00Z, 2026-11-13T05:00:00Z, 2026-10-21, true"
    })
    void refundedOnBoundaries(Instant approvedAt, Instant now, LocalDate refundedOn, boolean recorded) {
        ledger(inProgress().approve(new PaymentApproval(PAYMENT_KEY, PaymentMethod.VIRTUAL_ACCOUNT, null, approvedAt, "DONE", krw(129_000), null)), null);

        PaymentCancelExternalRefundResponse result =
            call(now, AMOUNT, Channel.OFF_PG, new Statement(71, "합성 환불 사유", refundedOn, "TEST-0001"));

        if (recorded) {
            assertThat(result.reason()).isEqualTo("UNRECONCILED_EVIDENCE");
        } else {
            assertUnconfirmedWithoutWrite(result, Reason.EVIDENCE_DATE_INVALID);
        }
    }

    @Test
    @DisplayName("오류 순서는 공용 판정과 같고, 근거 저장 경합은 409 PAYMENT_012 · 그 밖의 저장 실패는 그대로 나간다")
    void failuresPropagate() {
        ledger(payment, null);
        assertThatThrownBy(() -> facade(NOW).recordExternalRefund(PAYMENT_ID, ORDER_ID + 1, CLAIM, AMOUNT, CurrencyCode.KRW, Channel.OFF_PG, EVIDENCE))
            .isInstanceOfSatisfying(PaymentException.class, e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.CANCELLATION_KEY_REUSED));
        assertNoWrite();

        willThrow(new PaymentException(PaymentErrorCode.PAYMENT_REQUEST_CONFLICT)).willThrow(new DataIntegrityViolationException("synthetic"))
            .given(evidenceStore).insert(any());
        assertThatThrownBy(() -> call(Channel.OFF_PG, EVIDENCE))
            .isInstanceOfSatisfying(PaymentException.class, e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_REQUEST_CONFLICT));
        assertThatThrownBy(() -> call(Channel.OFF_PG, EVIDENCE)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @ParameterizedTest(name = "{0} · {1} · 대조={2}")
    @CsvSource({"PG_VERIFIED, OFF_PG, false", "UNRECONCILED_EVIDENCE, OFF_PG, true", "UNRECONCILED_EVIDENCE, PG, false",
        "CLAIM_ALREADY_RECORDED, PG, false", "EVIDENCE_CONFLICT, OFF_PG, true"})
    @DisplayName("기록됨 판정은 이유 · 채널 · 대조 여부가 맞는 조합만 만들 수 있다")
    void recordedInfoRejectsImpossibleCombination(Reason reason, Channel channel, boolean pgReconciled) {
        assertThatThrownBy(() -> PaymentCancelExternalRefundInfo.recorded(PAYMENT_ID, CLAIM, reason, channel, pgReconciled, PaymentStatus.DONE,
            krw(AMOUNT), krw(119_000))).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PG_VERIFIED", "UNRECONCILED_EVIDENCE", "CLAIM_ALREADY_RECORDED", "CLAIM_REFUND_SUCCEEDED"})
    void unconfirmedInfoRejectsConfirmedReasons(Reason reason) {
        assertThatThrownBy(() -> PaymentCancelExternalRefundInfo.unconfirmed(PAYMENT_ID, CLAIM, reason, PaymentStatus.DONE, krw(0), krw(129_000)))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
