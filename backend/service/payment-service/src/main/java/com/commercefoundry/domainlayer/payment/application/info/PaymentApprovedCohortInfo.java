package com.commercefoundry.domainlayer.payment.application.info;

import com.commercefoundry.domainlayer.payment.application.command.PaymentApprovedCohortQuery;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;

public record PaymentApprovedCohortInfo(PaymentApprovedCohortQuery query, Instant observedAt, List<Reference> references, Cursor next) {

    public record Reference(long paymentId, long orderId, Instant approvedAt, CurrencyCode currency) {
    }

    public record Cursor(Instant approvedAt, long paymentId) {
    }
}
