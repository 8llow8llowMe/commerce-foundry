package com.commercefoundry.domainlayer.campaign.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.entity.MarketingDeliveryEntity;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MarketingDeliveryRepository extends JpaRepository<MarketingDeliveryEntity, Long> {

    Optional<MarketingDeliveryEntity> findByScenarioAndMemberIdAndSubjectKey(MarketingScenario scenario, long memberId, String subjectKey);

    /** 회원별 발송 빈도 제한 집계 (#230) — {@code idx_marketing_delivery_member_id_finished_at} 을 탄다. */
    long countByMemberIdAndStatusInAndFinishedAtGreaterThanEqual(long memberId, Collection<MarketingDeliveryStatus> statuses, Instant since);
}
