package com.commercefoundry.domainlayer.payment.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.payment.adapter.out.persistence.entity.PaymentEntity;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownReason;
import jakarta.persistence.QueryHint;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.Repository;

/**
 * 결과 미확정 결제 후보의 읽기 전용 질의 (#224). 쪽마다 정적 JPQL 한 문장을 쓰고, 인덱스 {@code idx_payment_status_approval_started_at_id} 의
 * 순서 그대로 읽는다. 결제키 · 금액 · 주문 · 회원 칸은 고르지 않는다. 승인 시작 시각이 없는 행은 범위 조건에서 빠진다(UNKNOWN 은 DB 제약상 그 칸이 있다).
 */
public interface PaymentUnknownCandidateRepository extends Repository<PaymentEntity, Long> {

    @Query("""
        select p.id as paymentId, p.approvalStartedAt as approvalStartedAt, p.unknownReason as unknownReason
          from PaymentEntity p
         where p.status = com.commercefoundry.domainlayer.payment.domain.model.PaymentStatus.UNKNOWN
           and p.approvalStartedAt >= :fromInclusive
           and p.approvalStartedAt < :cutoffExclusive
         order by p.approvalStartedAt asc, p.id asc
        """)
    @QueryHints(@QueryHint(name = "jakarta.persistence.query.timeout", value = "2000"))
    List<Row> findUnknownCandidates(Instant fromInclusive, Instant cutoffExclusive, Limit limit);

    // 커서는 창 안에 있으므로 커서 시각을 인덱스 범위의 하한으로 쓴다.
    @Query("""
        select p.id as paymentId, p.approvalStartedAt as approvalStartedAt, p.unknownReason as unknownReason
          from PaymentEntity p
         where p.status = com.commercefoundry.domainlayer.payment.domain.model.PaymentStatus.UNKNOWN
           and p.approvalStartedAt >= :afterApprovalStartedAt
           and p.approvalStartedAt < :cutoffExclusive
           and (p.approvalStartedAt > :afterApprovalStartedAt or p.id > :afterPaymentId)
         order by p.approvalStartedAt asc, p.id asc
        """)
    @QueryHints(@QueryHint(name = "jakarta.persistence.query.timeout", value = "2000"))
    List<Row> findUnknownCandidatesAfter(Instant afterApprovalStartedAt, Instant cutoffExclusive, long afterPaymentId, Limit limit);

    interface Row {
        long getPaymentId();

        Instant getApprovalStartedAt();

        PaymentUnknownReason getUnknownReason();
    }
}
