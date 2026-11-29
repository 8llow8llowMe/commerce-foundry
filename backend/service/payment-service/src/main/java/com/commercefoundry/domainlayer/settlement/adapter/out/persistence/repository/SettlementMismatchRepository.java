package com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.entity.SettlementMismatchEntity;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SettlementMismatchRepository extends JpaRepository<SettlementMismatchEntity, Long> {

    /**
     * {@code uk_settlement_mismatch_payment_key_type} 로 찾는다 — (결제키, 종류) 순서로 읽어 이 트랜잭션이 행을 고치는 순서(flush 순서)를 정한다.
     * 다른 매출일의 대사가 같은 결제를 함께 고쳐도 같은 순서로 잠가 교착을 줄인다. 호출자가 목록을 나눠 IN 절 크기를 제한한다.
     */
    List<SettlementMismatchEntity> findAllByPaymentKeyInOrderByPaymentKeyAscMismatchTypeAsc(Collection<String> paymentKeys);
}
