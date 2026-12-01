package com.commercefoundry.domainlayer.order.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.ManualRefundObservationEntity;
import com.commercefoundry.domainlayer.order.application.port.out.query.ManualRefundAlertQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservationReason;
import jakarta.persistence.QueryHint;
import java.util.List;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;

public interface ManualRefundObservationRepository extends JpaRepository<ManualRefundObservationEntity, Long> {

    Page<ManualRefundObservationEntity> findByVisibleTrue(Pageable pageable);

    @Query("""
        select new com.commercefoundry.domainlayer.order.application.port.out.query.ManualRefundAlertQueryResult(
            c.generation, o.reason, count(o.claimId), min(o.firstObservedAt))
        from ManualRefundScanCursorEntity c
        left join ManualRefundObservationEntity o on o.visible = true and o.reason in :reasons
        where c.id = 1
        group by c.generation, o.reason
        """)
    @QueryHints(@QueryHint(name = "jakarta.persistence.query.timeout", value = "2000"))
    List<ManualRefundAlertQueryResult> summarizeVisibleAlerts(Set<ManualRefundObservationReason> reasons);
}
