package com.commercefoundry.domainlayer.customercareguide.application.service.processor;

import com.commercefoundry.domainlayer.customercareguide.application.command.CustomerCareGuideCommands;
import com.commercefoundry.domainlayer.customercareguide.application.exception.CustomerCareGuideErrorCode;
import com.commercefoundry.domainlayer.customercareguide.application.exception.CustomerCareGuideException;
import com.commercefoundry.domainlayer.customercareguide.application.info.CustomerCareGuideInfos;
import com.commercefoundry.domainlayer.customercareguide.application.port.out.CustomerCareGuideRepositoryPort;
import com.commercefoundry.domainlayer.customercareguide.domain.model.CustomerCareGuide;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class CustomerCareGuideProcessor {

    private final CustomerCareGuideRepositoryPort port;
    private final SnowflakeIdGenerator idGenerator;
    private final Clock clock;

    public CustomerCareGuideInfos.Detail detail(String locale) {
        return new CustomerCareGuideInfos.Detail(locale, port.find(locale).orElse(null));
    }

    public CustomerCareGuideInfos.Published published(String locale) {
        var result = port.findPublished(locale).orElseThrow(() -> new CustomerCareGuideException(CustomerCareGuideErrorCode.NOT_FOUND));
        return new CustomerCareGuideInfos.Published(result.locale(), result.deliveryPeriodText(), result.exchangeReturnText(), result.publishedAt());
    }

    public CustomerCareGuideInfos.Detail saveDraft(CustomerCareGuideCommands.SaveDraft command) {
        var texts = new CustomerCareGuide.Texts(command.deliveryPeriodText(), command.exchangeReturnText());
        var guide = port.saveDraft(command.locale(), command.expectedVersion(), texts, idGenerator.generateId());
        return new CustomerCareGuideInfos.Detail(command.locale(), guide);
    }

    public CustomerCareGuideInfos.Detail publish(long actorMemberId, CustomerCareGuideCommands.Publish command) {
        var guide = port.publish(command.locale(), command.expectedVersion(), command.reviewConfirmed(),
            actorMemberId, clock.instant().truncatedTo(ChronoUnit.MICROS));
        return new CustomerCareGuideInfos.Detail(command.locale(), guide);
    }
}
