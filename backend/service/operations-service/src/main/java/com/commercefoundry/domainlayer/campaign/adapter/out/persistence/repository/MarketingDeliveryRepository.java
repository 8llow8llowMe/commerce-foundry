package com.commercefoundry.domainlayer.campaign.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.entity.MarketingDeliveryEntity;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MarketingDeliveryRepository extends JpaRepository<MarketingDeliveryEntity, Long> {

    Optional<MarketingDeliveryEntity> findByScenarioAndMemberIdAndSubjectKey(MarketingScenario scenario, long memberId, String subjectKey);
}
