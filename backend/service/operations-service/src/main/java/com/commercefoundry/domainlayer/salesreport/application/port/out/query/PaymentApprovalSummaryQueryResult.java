package com.commercefoundry.domainlayer.salesreport.application.port.out.query;

import java.util.List;

/**
 * payment-service 정상 승인 집계 한 구간 ({@code payment-guide.md} 정상 승인 집계, #550). 승인액은 최초 승인 원금이다 — 취소 뒤에도 줄지 않아 순매출이 아니다.
 */
public record PaymentApprovalSummaryQueryResult(List<Group> groups) {

    public PaymentApprovalSummaryQueryResult {
        groups = List.copyOf(groups);
    }

    /** (통화, 결제수단 코드)별 승인 건수 · 승인 원금 합(최소 화폐 단위). */
    public record Group(String currency, String method, long approvalCount, long grossApprovedAmount) {
    }
}
