package com.commercefoundry.domainlayer.campaign.adapter.out.persistence;

import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.entity.MarketingDeliveryEntity;
import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.repository.MarketingDeliveryRepository;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingDeliveryRepositoryPort;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDelivery;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import java.time.Instant;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class MarketingDeliveryRepositoryAdapter implements MarketingDeliveryRepositoryPort {

    private final MarketingDeliveryRepository repository;

    @Override
    public Optional<MarketingDelivery> findById(long deliveryId) {
        return repository.findById(deliveryId).map(MarketingDeliveryEntity::toDomain);
    }

    @Override
    public Optional<MarketingDelivery> findByKey(MarketingScenario scenario, long memberId, String subjectKey) {
        return repository.findByScenarioAndMemberIdAndSubjectKey(scenario, memberId, subjectKey).map(MarketingDeliveryEntity::toDomain);
    }

    @Override
    public MarketingDelivery insert(MarketingDelivery delivery) {
        if (delivery.version() != null) {
            throw new IllegalArgumentException("이미 저장한 발송 예약입니다. deliveryId=" + delivery.id());
        }
        return repository.saveAndFlush(new MarketingDeliveryEntity(delivery)).toDomain();
    }

    @Override
    public MarketingDelivery update(MarketingDelivery delivery) {
        if (delivery.version() == null) {
            throw new IllegalArgumentException("저장하지 않은 발송 예약입니다. deliveryId=" + delivery.id());
        }
        return repository.saveAndFlush(new MarketingDeliveryEntity(delivery)).toDomain();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lockMemberForFrequencyCap(long deliveryId) {
        return !repository.lockMemberForFrequencyCap(deliveryId).isEmpty();
    }

    @Override
    public long countChannelAttemptsSince(long memberId, Instant since) {
        return repository.countByMemberIdAndStatusInAndFinishedAtGreaterThanEqual(memberId, MarketingDeliveryStatus.frequencyCapCounted(), since);
    }
}
