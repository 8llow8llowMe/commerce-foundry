package com.commercefoundry.domainlayer.campaign.adapter.out.persistence;

import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.entity.MarketingCampaignEntity;
import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.repository.MarketingCampaignRepository;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignErrorCode;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignException;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingCampaignRepositoryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.query.MarketingCampaignQueryResult;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaign;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaignStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.persistence.util.ConstraintViolations;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class MarketingCampaignRepositoryAdapter implements MarketingCampaignRepositoryPort {

    private static final String UK_ACTIVE_SCENARIO = "uk_marketing_campaign_active_scenario";

    private final MarketingCampaignRepository repository;

    @Override
    public Page<MarketingCampaignQueryResult> findPage(MarketingCampaignStatus status, int page, int size) {
        Pageable pageable = PageRequest.of(page, size, Sort.by("id").descending());
        Page<MarketingCampaignEntity> found = status == null ? repository.findAll(pageable) : repository.findAllByStatus(status, pageable);
        return found.map(MarketingCampaignRepositoryAdapter::toResult);
    }

    @Override
    public Optional<MarketingCampaignQueryResult> findById(long campaignId) {
        return repository.findById(campaignId).map(MarketingCampaignRepositoryAdapter::toResult);
    }

    @Override
    public boolean existsOtherActive(MarketingScenario scenario, long campaignId) {
        return repository.existsByActiveScenarioAndIdNot(scenario.name(), campaignId);
    }

    @Override
    public Optional<Long> findActiveId(MarketingScenario scenario) {
        return repository.findIdByActiveScenario(scenario.name());
    }

    @Override
    public MarketingCampaignQueryResult insert(MarketingCampaign campaign) {
        if (campaign.version() != null) {
            throw new IllegalArgumentException("이미 저장한 캠페인입니다. campaignId=" + campaign.id());
        }
        return toResult(repository.saveAndFlush(MarketingCampaignEntity.create(campaign)));
    }

    /** 새 엔티티를 merge 하지 않고 읽은 행에 옮긴다 — merge 는 응답에 쓸 생성 시각을 비운다. 읽은 뒤 끼어든 커밋은 flush 의 버전 비교가 잡는다. */
    @Override
    public MarketingCampaignQueryResult update(MarketingCampaign campaign) {
        if (campaign.version() == null) {
            throw new IllegalArgumentException("저장하지 않은 캠페인입니다. campaignId=" + campaign.id());
        }
        MarketingCampaignEntity entity = repository.findById(campaign.id()).orElseThrow(() -> new CampaignException(CampaignErrorCode.CAMPAIGN_NOT_FOUND));
        if (!campaign.version().equals(entity.getVersion())) {
            throw new CampaignException(CampaignErrorCode.CAMPAIGN_VERSION_CONFLICT);
        }
        entity.apply(campaign);
        try {
            return toResult(repository.saveAndFlush(entity));
        } catch (OptimisticLockingFailureException exception) {
            throw new CampaignException(CampaignErrorCode.CAMPAIGN_VERSION_CONFLICT, exception);
        } catch (DataIntegrityViolationException exception) {
            if (ConstraintViolations.violates(exception, UK_ACTIVE_SCENARIO)) {
                throw new CampaignException(CampaignErrorCode.CAMPAIGN_SCENARIO_ALREADY_ACTIVE, exception);
            }
            throw exception;
        }
    }

    private static MarketingCampaignQueryResult toResult(MarketingCampaignEntity entity) {
        return new MarketingCampaignQueryResult(entity.toDomain(), entity.getCreatedAt(), entity.getUpdatedAt());
    }
}
