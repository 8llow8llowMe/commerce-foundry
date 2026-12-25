package com.commercefoundry.domainlayer.payment.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.payment.domain.model.UnreconciledRefundEvidence;
import com.commercefoundry.domainlayer.payment.domain.model.UnreconciledRefundEvidence.Statement;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

/** 넣기 전용이다 — 수정 메서드가 없고 {@code @Immutable} 이라 Hibernate 도 UPDATE 를 내지 않는다. */
@Entity
@Immutable
@Table(name = "payment_unreconciled_refund_evidence", comment = "결제사 대조 없이 기록한 PG 밖 환불의 최초 근거",
    check = @CheckConstraint(name = "ck_payment_unreconciled_refund_evidence_values",
        constraint = "claim_id > 0 and payment_id > 0 and actor_id > 0 and length(trim(reason)) > 0 and length(transfer_reference) > 0"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class UnreconciledRefundEvidenceEntity {
    @Id
    @Column(comment = "클레임 아이디 (FK: payment_cancel.claim_id)")
    private Long claimId;

    @Column(nullable = false, comment = "결제 아이디 (FK: payment.id)")
    private Long paymentId;

    @Column(nullable = false, comment = "확정 관리자 아이디 (외부 FK: auth-service member.id)")
    private Long actorId;

    @Column(nullable = false, length = UnreconciledRefundEvidence.REASON_MAX_LENGTH, comment = "환불 확정 사유. 개인정보 입력 금지")
    private String reason;

    @Column(nullable = false, comment = "관리자가 신고한 환불일. 시간대 없는 날짜")
    private LocalDate refundedOn;

    @Column(nullable = false, length = UnreconciledRefundEvidence.TRANSFER_REFERENCE_MAX_LENGTH, comment = "이체 확인번호. 계좌번호 입력 금지")
    private String transferReference;

    @Column(nullable = false, comment = "payment 근거 기록 시각")
    private Instant recordedAt;

    public UnreconciledRefundEvidenceEntity(UnreconciledRefundEvidence evidence) {
        this.claimId = evidence.claimId();
        this.paymentId = evidence.paymentId();
        this.actorId = evidence.statement().actorId();
        this.reason = evidence.statement().reason();
        this.refundedOn = evidence.statement().refundedOn();
        this.transferReference = evidence.statement().transferReference();
        this.recordedAt = evidence.recordedAt();
    }

    public UnreconciledRefundEvidence toDomain() {
        return new UnreconciledRefundEvidence(claimId, paymentId, new Statement(actorId, reason, refundedOn, transferReference), recordedAt);
    }
}
