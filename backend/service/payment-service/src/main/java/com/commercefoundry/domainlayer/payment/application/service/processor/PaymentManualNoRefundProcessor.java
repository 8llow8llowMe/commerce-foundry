package com.commercefoundry.domainlayer.payment.application.service.processor;

import com.commercefoundry.domainlayer.payment.application.exception.PaymentErrorCode;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentException;
import com.commercefoundry.domainlayer.payment.application.info.PaymentCancelVoidInfo;
import com.commercefoundry.domainlayer.payment.application.info.PaymentCancelVoidInfo.Reason;
import com.commercefoundry.domainlayer.payment.application.port.out.ManualNoRefundEvidenceStore;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentAutoCancelStore;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentCancelPersistencePort;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentCancelVoidProcessor.Candidate;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentCancelVoidProcessor.Decided;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentCancelVoidProcessor.LockedLedger;
import com.commercefoundry.domainlayer.payment.domain.model.ManualNoRefundEvidence;
import com.commercefoundry.domainlayer.payment.domain.model.Payment;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentAutoCancel;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancelLedger;
import com.commercefoundry.global.properties.PaymentCancelVoidProperties;
import com.commercefoundry.shared.commerce.Money;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** order-service가 권한 확인 뒤 전달한 확인 근거를 결제 행 잠금 아래 봉인과 함께 기록한다. */
@Component
@RequiredArgsConstructor
public class PaymentManualNoRefundProcessor {
    private final PaymentCancelVoidProcessor voidProcessor;
    private final PaymentCancelPersistencePort cancelPort;
    private final PaymentAutoCancelStore automaticCancels;
    private final ManualNoRefundEvidenceStore evidenceStore;
    private final PaymentCancelVoidProperties properties;
    private final Clock clock;

    @Transactional(timeout = 5)
    public PaymentCancelVoidInfo seal(long paymentId, long orderId, long claimId, Money amount,
        long actorId, ManualNoRefundEvidence.Source source, String memo) {
        LockedLedger snapshot = voidProcessor.lockLedger(paymentId, orderId, claimId, amount);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        ManualNoRefundEvidence evidence = new ManualNoRefundEvidence(claimId, paymentId, actorId, source, memo, now);
        Payment payment = snapshot.payment();
        PaymentCancelLedger ledger = consistentLedger(snapshot);
        if (ledger == null) {
            return unconfirmed(snapshot, claimId, Reason.LOCAL_LEDGER_MISMATCH, Money.zero(amount.currency()));
        }

        var inspection = voidProcessor.inspectLocal(snapshot, claimId, amount, ledger);
        if (inspection instanceof Decided decided) {
            return decided.info();
        }
        Candidate candidate = (Candidate) inspection;
        if (payment.supportsPgRetentionInquiry()) {
            return unconfirmed(snapshot, claimId, Reason.PG_CHECK_SUPPORTED, candidate.retained());
        }
        if (snapshot.entries().stream().anyMatch(row -> row.claimId() != claimId
            && PaymentCancelVoidProcessor.classify(row, now, properties.rejectionSettleGrace()) == Reason.REJECTION_SETTLING)) {
            return unconfirmed(snapshot, claimId, Reason.OTHER_CANCEL_SETTLING, candidate.retained());
        }
        // 주문 반영 실패는 자동 취소 intent보다 먼저 커밋될 수 있다.
        if (payment.orderSyncFailureCode() != null
            || automaticCancels.find(paymentId).filter(intent -> intent.state() != PaymentAutoCancel.State.SUCCEEDED).isPresent()) {
            return unconfirmed(snapshot, claimId, Reason.AUTO_CANCEL_UNRESOLVED, candidate.retained());
        }

        var recorded = evidenceStore.find(claimId);
        if (recorded.isPresent()) {
            ManualNoRefundEvidence first = recorded.get();
            if (snapshot.claim() == null || first.paymentId() != paymentId || first.actorId() != actorId
                || first.source() != source || !first.memo().equals(memo)) {
                throw new PaymentException(PaymentErrorCode.CANCELLATION_KEY_REUSED);
            }
        } else {
            if (snapshot.claim() == null) {
                cancelPort.insertVoided(PaymentCancel.voided(claimId, paymentId, amount));
            }
            evidenceStore.insert(evidence);
        }
        return PaymentCancelVoidInfo.confirmed(paymentId, claimId, Reason.MANUAL_CONFIRMATION, payment.status(), candidate.retained());
    }

    private static PaymentCancelLedger consistentLedger(LockedLedger snapshot) {
        Payment payment = snapshot.payment();
        Money paid = payment.amount();
        if (snapshot.entries().stream().anyMatch(row -> row.amount().currency() != paid.currency())) {
            return null;
        }
        PaymentCancelLedger ledger;
        try {
            ledger = PaymentCancelLedger.of(snapshot.entries(), paid.currency());
        } catch (ArithmeticException overflow) {
            return null;
        }
        if (ledger.refundedTotal().isGreaterThan(paid)) {
            return null;
        }
        boolean consistent = switch (payment.status()) {
            case DONE -> ledger.pgCanceled().isZero();
            case PARTIAL_CANCELED -> !ledger.pgCanceled().isZero() && !ledger.pgCanceled().equals(paid);
            case CANCELED -> ledger.pgCanceled().equals(paid);
            default -> true; // 기존 로컬 판정에서 미지원 결제 상태로 거절한다.
        };
        return consistent ? ledger : null;
    }

    private static PaymentCancelVoidInfo unconfirmed(LockedLedger snapshot, long claimId, Reason reason, Money retained) {
        boolean sealed = snapshot.claim() != null && snapshot.claim().status().refusesRefund();
        return PaymentCancelVoidInfo.unconfirmed(snapshot.payment().id(), claimId, reason, snapshot.payment().status(), retained, sealed);
    }
}
