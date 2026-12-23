package com.commercefoundry.domainlayer.campaign.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.entity.MarketingCampaignEntity;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaignStatus;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface MarketingCampaignRepository extends JpaRepository<MarketingCampaignEntity, Long> {

    Page<MarketingCampaignEntity> findAllByStatus(MarketingCampaignStatus status, Pageable pageable);

    boolean existsByActiveScenarioAndIdNot(String activeScenario, Long id);

    /** {@code active_scenario} 유니크 키라 많아야 한 건이다. */
    @Query("select campaign.id from MarketingCampaignEntity campaign where campaign.activeScenario = :activeScenario")
    Optional<Long> findIdByActiveScenario(String activeScenario);
}
