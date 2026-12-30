package com.commercefoundry.domainlayer.order.application.command;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;

/** 주문 소유 관측 범위와 결제 소유 원천에서 대조할 승인 참조. */
public record OrderContributionObservationQuery(Instant from, Instant to, CurrencyCode currency, List<Reference> expectedApprovals) {

    public static final int MAX_APPROVALS = 1_000;

    public OrderContributionObservationQuery {
        expectedApprovals = List.copyOf(expectedApprovals);
    }

    public record Reference(long orderId, long paymentId, Instant approvedAt, CurrencyCode currency) {
    }
}
