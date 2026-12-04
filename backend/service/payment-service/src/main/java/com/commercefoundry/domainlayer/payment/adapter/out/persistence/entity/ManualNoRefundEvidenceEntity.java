package com.commercefoundry.domainlayer.payment.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.payment.domain.model.ManualNoRefundEvidence;
import com.commercefoundry.domainlayer.payment.domain.model.ManualNoRefundEvidence.Source;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "payment_manual_no_refund_evidence", comment = "수동 무환불 봉인 최초 확인 근거",
    check = @CheckConstraint(name = "ck_payment_manual_no_refund_evidence_values",
        constraint = "claim_id > 0 and payment_id > 0 and actor_id > 0 and length(trim(memo)) > 0"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ManualNoRefundEvidenceEntity {
    @Id
    @Column(comment = "클레임 아이디 (FK: payment_cancel.claim_id)")
    private Long claimId;

    @Column(nullable = false, comment = "결제 아이디 (FK: payment.id)")
    private Long paymentId;

    @Column(nullable = false, comment = "확인 관리자 아이디 (외부 FK: auth-service member.id)")
    private Long actorId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, comment = "확인 출처")
    private Source source;

    @Column(nullable = false, length = ManualNoRefundEvidence.MEMO_MAX_LENGTH, comment = "확인 메모. 개인정보 입력 금지")
    private String memo;

    @Column(nullable = false, comment = "payment 근거 기록 시각")
    private Instant recordedAt;

    public ManualNoRefundEvidenceEntity(ManualNoRefundEvidence evidence) {
        this.claimId = evidence.claimId();
        this.paymentId = evidence.paymentId();
        this.actorId = evidence.actorId();
        this.source = evidence.source();
        this.memo = evidence.memo();
        this.recordedAt = evidence.recordedAt();
    }

    public ManualNoRefundEvidence toDomain() {
        return new ManualNoRefundEvidence(claimId, paymentId, actorId, source, memo, recordedAt);
    }
}
