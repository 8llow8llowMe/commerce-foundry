package com.commercefoundry.domainlayer.order.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.ManualRefundObservationEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ManualRefundObservationRepository extends JpaRepository<ManualRefundObservationEntity, Long> {

    Page<ManualRefundObservationEntity> findByVisibleTrue(Pageable pageable);
}
