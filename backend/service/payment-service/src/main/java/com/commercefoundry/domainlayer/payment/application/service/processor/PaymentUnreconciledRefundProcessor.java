package com.commercefoundry.domainlayer.payment.application.service.processor;

import com.commercefoundry.domainlayer.payment.application.info.PaymentCancelExternalRefundInfo;
import com.commercefoundry.domainlayer.payment.application.info.PaymentCancelExternalRefundInfo.Channel;
import com.commercefoundry.domainlayer.payment.application.info.PaymentCancelExternalRefundInfo.Outcome;
import com.commercefoundry.domainlayer.payment.application.info.PaymentCancelExternalRefundInfo.Reason;
import com.commercefoundry.domainlayer.payment.application.port.out.ManualNoRefundEvidenceStore;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentCancelPersistencePort;
import com.commercefoundry.domainlayer.payment.application.port.out.UnreconciledRefundEvidenceStore;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentCancelExternalRefundProcessor.Candidate;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentCancelExternalRefundProcessor.Decided;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentCancelExternalRefundProcessor.Inspection;
import com.commercefoundry.domainlayer.payment.domain.model.Payment;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel;
import com.commercefoundry.domainlayer.payment.domain.model.UnreconciledRefundEvidence;
import com.commercefoundry.domainlayer.payment.domain.model.UnreconciledRefundEvidence.Statement;
import com.commercefoundry.shared.commerce.Money;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * PG 잔액으로 대조할 수 없는 결제의 PG 밖 환불을, 관리자가 낸 근거로 기록한다 (#879, {@code payment-guide.md} §8).
 *
 * <p>공용 판정({@link PaymentCancelExternalRefundProcessor#inspect})을 같은 트랜잭션에서 먼저 돌리고, 그 판정이 남긴 후보에만 이 규칙을 더한다.
 * PG 를 부르지 않으므로 판정과 기록을 나누지 않는다 — 결제 행 잠금 한 번 안에서 원장 행과 근거 행을 함께 넣는다.
 * 대조할 수 있는 결제와 PG 채널은 후보를 그대로 돌려줘 PG 검증을 받게 하고 근거는 쓰지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PaymentUnreconciledRefundProcessor {

    /** 이미 기록된 클레임에 다른 환불일 · 확인번호가 왔다는 이상 신호 코드 — 같은 환불을 두 번 송금했을 수 있다. */
    public static final String EVIDENCE_CONFLICT = "PAYMENT_EXTERNAL_REFUND_EVIDENCE_CONFLICT";
    /** 결과를 모르는 우리 PG 취소({@code PENDING})를 대조 없이 PG 밖 환불로 바꿨다는 이상 신호 코드 — PG 에서도 환불됐을 수 있다. */
    public static final String UNRECONCILED_PENDING = "PAYMENT_EXTERNAL_REFUND_UNRECONCILED_PENDING";

    /** 환불일은 시간대 없는 날짜이고 이 엔진에는 업무 시간대가 없다. 날짜가 가장 앞선 · 뒤진 시간대로 넓게 잡아 정당한 날짜를 거절하지 않는다. */
    private static final ZoneOffset DATE_AHEAD_MOST = ZoneOffset.ofHours(14);
    private static final ZoneOffset DATE_BEHIND_MOST = ZoneOffset.ofHours(-12);

    private final PaymentCancelExternalRefundProcessor externalRefunds;
    private final PaymentCancelPersistencePort cancelPort;
    private final ManualNoRefundEvidenceStore noRefundEvidence;
    private final UnreconciledRefundEvidenceStore evidenceStore;
    private final Clock clock;

    /**
     * @return 확정된 판정, 또는 PG 검증을 받아야 하는 후보(대조할 수 있는 결제 · PG 채널)
     * @throws com.commercefoundry.domainlayer.payment.application.exception.PaymentException 공용 판정과 같다. 같은 claimId 가 다른 결제에 먼저 커밋됐으면
     *     409 {@code PAYMENT_012}
     */
    @Transactional(timeout = 5)
    public Inspection inspectOrRecord(long paymentId, long orderId, long claimId, Money amount, Channel channel, Statement statement) {
        Inspection inspection = externalRefunds.inspect(paymentId, orderId, claimId, amount, channel);
        if (inspection instanceof Decided decided) {
            return conflicts(decided.info(), statement) ? conflict(decided.info()) : decided;
        }
        Candidate candidate = (Candidate) inspection;
        if (channel != Channel.OFF_PG || candidate.payment().supportsPgRetentionInquiry()) {
            return candidate;
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Reason refusal = refusal(candidate, statement, now);
        return new Decided(refusal == null ? record(candidate, statement, now) : candidate.unconfirmed(refusal));
    }

    private boolean conflicts(PaymentCancelExternalRefundInfo info, Statement statement) {
        return info.outcome() == Outcome.RECORDED
            && evidenceStore.find(info.claimId()).filter(first -> !first.statement().sameTransfer(statement)).isPresent();
    }

    private static Decided conflict(PaymentCancelExternalRefundInfo recorded) {
        log.warn("external refund evidence differs from the recorded one. code={}, paymentId={}, claimId={}",
            EVIDENCE_CONFLICT, recorded.paymentId(), recorded.claimId());
        return new Decided(PaymentCancelExternalRefundInfo.unconfirmed(recorded.paymentId(), recorded.claimId(), Reason.EVIDENCE_CONFLICT,
            recorded.paymentStatus(), recorded.refundedAmount(), recorded.retainedAmount()));
    }

    private Reason refusal(Candidate candidate, Statement statement, Instant now) {
        // 수동 봉인(#795)은 정착한 REJECTED 행을 그대로 두고 근거만 넣는다 — 행 상태만 보면 '환불 없음'과 '환불함' 근거가 같은 claimId 에 함께 남는다.
        if (noRefundEvidence.find(candidate.claimId()).isPresent()) {
            return Reason.CLAIM_VOIDED;
        }
        // 외부 환불이 아닌 행에 근거가 이미 있거나 결제 상태가 원장과 다르면 운영 SQL 등으로 어긋난 것이다.
        if (evidenceStore.find(candidate.claimId()).isPresent() || !candidate.ledger().explains(candidate.payment())) {
            return Reason.LOCAL_LEDGER_MISMATCH;
        }
        return refundedOnInRange(statement.refundedOn(), candidate.payment().approvedAt(), now) ? null : Reason.EVIDENCE_DATE_INVALID;
    }

    private static boolean refundedOnInRange(LocalDate refundedOn, Instant approvedAt, Instant now) {
        return !refundedOn.isAfter(LocalDate.ofInstant(now, DATE_AHEAD_MOST))
            && (approvedAt == null || !refundedOn.isBefore(LocalDate.ofInstant(approvedAt, DATE_BEHIND_MOST)));
    }

    private PaymentCancelExternalRefundInfo record(Candidate candidate, Statement statement, Instant now) {
        Payment payment = candidate.payment();
        long claimId = candidate.claimId();
        PaymentCancel.Status target = candidate.channel().status();
        cancelPort.recordExternalRefund(cancelPort.findByClaimId(claimId)
            .map(existing -> existing.externallyRefunded(target))
            .orElseGet(() -> PaymentCancel.externallyRefunded(claimId, payment.id(), candidate.amount(), target)));
        evidenceStore.insert(new UnreconciledRefundEvidence(claimId, payment.id(), statement, now));
        if (candidate.claimStatus() == PaymentCancel.Status.PENDING) {
            log.warn("external refund recorded without PG reconciliation over an unconfirmed PG cancel. code={}, paymentId={}, claimId={}, "
                + "previousClaimStatus={}, paymentStatus={}", UNRECONCILED_PENDING, payment.id(), claimId, candidate.claimStatus(), payment.status());
        } else {
            log.info("external refund recorded without PG reconciliation. paymentId={}, claimId={}, previousClaimStatus={}, paymentStatus={}",
                payment.id(), claimId, candidate.claimStatus(), payment.status());
        }
        Money refunded = candidate.ledger().refundedTotal().plus(candidate.amount());
        return PaymentCancelExternalRefundInfo.recorded(payment.id(), claimId, Reason.UNRECONCILED_EVIDENCE, candidate.channel(), false,
            payment.status(), refunded, payment.amount().minus(refunded));
    }
}
