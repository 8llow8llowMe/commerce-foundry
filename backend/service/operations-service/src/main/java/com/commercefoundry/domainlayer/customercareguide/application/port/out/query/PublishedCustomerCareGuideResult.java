package com.commercefoundry.domainlayer.customercareguide.application.port.out.query;

import java.time.Instant;

public record PublishedCustomerCareGuideResult(String locale, String deliveryPeriodText, String exchangeReturnText, Instant publishedAt) {}
