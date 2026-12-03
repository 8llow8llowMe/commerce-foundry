package com.commercefoundry.domainlayer.customercareguide.application.port.out;

import com.commercefoundry.domainlayer.customercareguide.application.port.out.query.PublishedCustomerCareGuideResult;
import com.commercefoundry.domainlayer.customercareguide.domain.model.CustomerCareGuide;
import java.time.Instant;
import java.util.Optional;

public interface CustomerCareGuideRepositoryPort {
    Optional<CustomerCareGuide> find(String locale);

    Optional<PublishedCustomerCareGuideResult> findPublished(String locale);

    CustomerCareGuide saveDraft(String locale, Long expectedVersion, CustomerCareGuide.Texts texts, long newId);

    CustomerCareGuide publish(String locale, Long expectedVersion, boolean reviewConfirmed, long actorMemberId, Instant now);
}
