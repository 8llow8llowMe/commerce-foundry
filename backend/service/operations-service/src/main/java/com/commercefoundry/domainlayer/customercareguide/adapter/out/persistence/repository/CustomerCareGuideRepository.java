package com.commercefoundry.domainlayer.customercareguide.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.customercareguide.adapter.out.persistence.entity.CustomerCareGuideEntity;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CustomerCareGuideRepository extends JpaRepository<CustomerCareGuideEntity, Long> {
    Optional<CustomerCareGuideEntity> findByLocale(String locale);

    Optional<PublishedGuide> findPublishedByLocaleAndPublishedAtIsNotNull(String locale);

    interface PublishedGuide {
        String getLocale();

        String getPublishedDeliveryPeriodText();

        String getPublishedExchangeReturnText();

        Instant getPublishedAt();
    }
}
