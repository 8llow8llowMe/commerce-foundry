package com.commercefoundry.domainlayer.campaign.application.port.out.query;

import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import java.time.Instant;

/** 예약 원장의 조회용 열이다. */
public record MarketingDeliveryHistoryQueryResult(
    long deliveryId, MarketingScenario scenario, Instant createdAt, Instant scheduledAt, MarketingDeliveryStatus status, Instant finishedAt
) {}
