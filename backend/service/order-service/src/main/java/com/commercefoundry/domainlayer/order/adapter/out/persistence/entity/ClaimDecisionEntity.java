package com.commercefoundry.domainlayer.order.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimDecisionHistory.Kind;
import com.commercefoundry.domainlayer.order.domain.model.ClaimDecisionHistory;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "claim_decision", comment = "어드민 클레임 결정 누적 이력", indexes = @Index(name = "idx_claim_decision_claim_id_id", columnList = "claim_id,id"),
    check = @CheckConstraint(name = "ck_claim_decision_fields", constraint = """
        claim_id > 0 and decided_by_member_id > 0 and length(trim(reason)) > 0
        and ((kind = 'RETURN_REJECTION' and previous_failure_code is null)
            or (kind <> 'RETURN_REJECTION' and previous_failure_code is not null and length(trim(previous_failure_code)) > 0))
        """))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ClaimDecisionEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(comment = "결정 이력 저장 순번")
    private Long id;

    @Column(nullable = false, comment = "클레임 아이디 (claim.id)")
    private long claimId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24, comment = "운영자 결정 종류")
    private Kind kind;

    @Column(nullable = false, length = 200, comment = "결정 사유. 개인정보 입력 금지")
    private String reason;

    @Column(nullable = false, comment = "결정 관리자 아이디 (auth-service member.id)")
    private long decidedByMemberId;

    @Column(nullable = false, comment = "결정 시각")
    private Instant decidedAt;

    @Column(length = 40, comment = "결정 직전 실패 코드")
    private String previousFailureCode;

    public ClaimDecisionHistory toHistory() {
        return new ClaimDecisionHistory(kind, reason, decidedAt);
    }

    public ClaimDecisionEntity(Claim claim, Kind kind) {
        Claim.Decision decision = claim.decision();
        this.claimId = claim.id();
        this.kind = kind;
        this.reason = decision.reason();
        this.decidedByMemberId = decision.decidedByMemberId();
        this.decidedAt = decision.decidedAt();
        this.previousFailureCode = decision.previousFailureCode();
    }
}
