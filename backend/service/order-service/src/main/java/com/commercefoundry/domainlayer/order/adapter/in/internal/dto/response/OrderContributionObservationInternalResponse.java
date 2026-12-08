package com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderContributionSourceInternalResponse.OrderItem;
import java.time.Instant;
import java.util.List;

/** 단일 요청의 주문 관측. readStartedAt은 전체 승인 마감이나 관측 재사용의 증거가 아니다. */
public record OrderContributionObservationInternalResponse(
    Instant from, Instant to, String currency, Instant readStartedAt, List<OrderItem> paidOrders, List<Decision> expectedDecisions
) {

    public record Decision(Reference reference, String status, String orderPaymentId, String recordedResult,
                           boolean reservationRestorationClaimRecorded, Instant reservationRestoredAt) {
    }

    public record Reference(String orderId, String paymentId, Instant approvedAt, String currency) {
    }
}
