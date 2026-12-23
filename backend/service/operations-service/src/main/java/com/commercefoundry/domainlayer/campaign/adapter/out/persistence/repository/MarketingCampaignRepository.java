package com.commercefoundry.domainlayer.campaign.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.entity.MarketingCampaignEntity;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaignStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MarketingCampaignRepository extends JpaRepository<MarketingCampaignEntity, Long> {

    Page<MarketingCampaignEntity> findAllByStatus(MarketingCampaignStatus status, Pageable pageable);

    boolean existsByActiveScenarioAndIdNot(String activeScenario, Long id);
}
