package com.commercefoundry.domainlayer.payment.application.port.out.query;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;

public record PaymentApprovedReferenceQueryResult(long paymentId, long orderId, Instant approvedAt, CurrencyCode currency) {
}
