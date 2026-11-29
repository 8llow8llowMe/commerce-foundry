package com.commercefoundry.domainlayer.payment.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.payment.adapter.out.persistence.entity.PaymentCancelEntity;
import jakarta.persistence.QueryHint;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.QueryHints;

public interface PaymentCancelRepository extends JpaRepository<PaymentCancelEntity, Long> {
    List<PaymentCancelEntity> findAllByPaymentId(Long paymentId);

    /**
     * 정산 대사(#219) — 결제 아이디 목록의 취소 원장 행 전부({@code idx_payment_cancel_payment_id}). 호출자가 목록을 나눠 IN 절 크기를 제한한다.
     * 읽기만 하는 조회라 Hibernate 읽기 전용 힌트로 영속성 컨텍스트가 변경 감지 스냅숏을 만들지 않게 한다.
     */
    @QueryHints(@QueryHint(name = "org.hibernate.readOnly", value = "true"))
    List<PaymentCancelEntity> findAllByPaymentIdIn(Collection<Long> paymentIds);
}
