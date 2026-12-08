package com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.response;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;

/** 결제 원장 관측. 주문 반영, 확정 제외 및 상류 승인 완결성은 이 응답으로 확정하지 않는다. */
public record PaymentApprovedCohortResponse(
    Instant from, Instant to, CurrencyCode currency, Instant observedAt, List<Reference> references
) {

    public record Reference(String paymentId, String orderId, Instant approvedAt, CurrencyCode currency) {
    }
}
