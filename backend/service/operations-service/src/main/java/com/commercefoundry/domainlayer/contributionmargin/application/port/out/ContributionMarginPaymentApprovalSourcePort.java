package com.commercefoundry.domainlayer.contributionmargin.application.port.out;

import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;

/** 결제 원장의 단일 관측. 마감 또는 주문 반영의 증거는 포함하지 않는다. */
public interface ContributionMarginPaymentApprovalSourcePort {

    int MAX_REFERENCES = 100;

    List<Reference> findApprovals(Query query);

    record Reference(long orderId, long paymentId, Instant approvedAt, CurrencyCode currency) {
    }
}
