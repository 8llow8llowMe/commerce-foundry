package com.commercefoundry.domainlayer.order.application.command;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;

public record OrderContributionSourceQuery(Instant from, Instant to, CurrencyCode currency, int size, Instant afterApprovedAt, Long afterApprovalId) {

    public static final int MAX_SIZE = 50;
}
