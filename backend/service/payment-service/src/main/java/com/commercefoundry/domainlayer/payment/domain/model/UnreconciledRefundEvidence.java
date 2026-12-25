package com.commercefoundry.domainlayer.payment.domain.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

/**
 * 결제사 대조 없이 기록한 PG 밖 환불의 최초 근거 (#879, {@code payment-guide.md} §8). 이 행이 있으면 그 환불 기록은 PG 잔액으로 확인하지 않은 것이다.
 * 사유 · 이체 확인번호는 로그 · 예외 문구 · {@link #toString()} 에 싣지 않는다.
 */
public record UnreconciledRefundEvidence(long claimId, long paymentId, Statement statement, Instant recordedAt) {

    /** 사유 규칙은 수동 무환불 봉인(#795)의 확인 메모와 같다. */
    public static final int REASON_MAX_LENGTH = ManualNoRefundEvidence.MEMO_MAX_LENGTH;
    public static final String REASON_PATTERN = ManualNoRefundEvidence.MEMO_PATTERN;
    public static final int TRANSFER_REFERENCE_MAX_LENGTH = 50;
    /** 하이픈만으로는 이체를 찾을 수 없어 영문이나 숫자를 하나 이상 요구한다. order-service 가 같은 식을 쓴다. */
    public static final String TRANSFER_REFERENCE_PATTERN = "(?=.*[A-Za-z0-9])[A-Za-z0-9-]{1,50}";

    public UnreconciledRefundEvidence {
        if (claimId <= 0 || paymentId <= 0) {
            throw new IllegalArgumentException("Invalid unreconciled refund evidence");
        }
        Objects.requireNonNull(statement, "statement");
        Objects.requireNonNull(recordedAt, "recordedAt");
    }

    public static boolean isReason(String value) {
        return value != null && !value.isBlank() && value.length() <= REASON_MAX_LENGTH && value.matches(REASON_PATTERN);
    }

    public static boolean isTransferReference(String value) {
        return value != null && value.matches(TRANSFER_REFERENCE_PATTERN);
    }

    @Override
    public String toString() {
        return "UnreconciledRefundEvidence[claimId=%s, paymentId=%s, recordedAt=%s]".formatted(claimId, paymentId, recordedAt);
    }

    /**
     * 관리자가 환불을 확정하며 낸 근거. 받은 값을 다듬지 않는다.
     *
     * @param actorId 확정한 관리자 — 권한은 order-service 가 확인했다
     * @param refundedOn 돈을 보낸 날짜 — 시각 · 시간대가 없다
     * @param transferReference 이체 확인번호
     */
    public record Statement(long actorId, String reason, LocalDate refundedOn, String transferReference) {

        public Statement {
            if (actorId <= 0 || !isReason(reason) || !isTransferReference(transferReference)) {
                throw new IllegalArgumentException("Invalid unreconciled refund evidence");
            }
            Objects.requireNonNull(refundedOn, "refundedOn");
        }

        /** 같은 이체를 가리키는가 — 환불일 · 확인번호만 본다. 행위자 · 사유가 달라도 같은 환불의 재요청이다. */
        public boolean sameTransfer(Statement other) {
            return refundedOn.equals(other.refundedOn) && transferReference.equals(other.transferReference);
        }

        @Override
        public String toString() {
            return "UnreconciledRefundEvidence.Statement[masked]";
        }
    }
}
