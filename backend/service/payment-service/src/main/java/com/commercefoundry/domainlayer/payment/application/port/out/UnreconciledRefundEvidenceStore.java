package com.commercefoundry.domainlayer.payment.application.port.out;

import com.commercefoundry.domainlayer.payment.domain.model.UnreconciledRefundEvidence;
import java.util.Optional;

/** 결제사 대조 없이 기록한 환불의 근거 (#879). 넣기만 한다 — 고치거나 지우는 메서드를 두지 않는다. */
public interface UnreconciledRefundEvidenceStore {
    Optional<UnreconciledRefundEvidence> find(long claimId);
    /** 원장 행과 같은 트랜잭션에서만 부른다. 같은 claimId 의 근거가 먼저 커밋됐으면 409 {@code PAYMENT_012} 다. */
    void insert(UnreconciledRefundEvidence evidence);
}
