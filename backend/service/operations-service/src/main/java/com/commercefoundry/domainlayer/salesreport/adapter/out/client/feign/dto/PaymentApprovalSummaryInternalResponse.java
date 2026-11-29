package com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto;

import java.time.Instant;
import java.util.List;

/**
 * payment-service {@code GET /internal/v1/payments/approval-summary} 의 {@code dataBody} (#550). 칸은 모두 래퍼 타입이다 — 빠진 칸은 support 가 거절한다.
 */
public record PaymentApprovalSummaryInternalResponse(
    Instant from,

    Instant to,

    List<Group> groups
) {

    public record Group(
        Method method,

        Long approvalCount,

        Money grossApprovedAmount
    ) {
    }

    /** 결제수단 metadata — 저장은 코드만 한다. */
    public record Method(
        String code,

        String name,

        String description
    ) {
    }

    /** 최소 화폐 단위 정수 + 통화 코드. */
    public record Money(
        Long amount,

        String currency
    ) {
    }
}
