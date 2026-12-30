package com.commercefoundry.domainlayer.contributionmargin.application.port.out;

import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;

/** 결제 원장의 승인 참조 전체. 마감 또는 주문 반영의 증거는 포함하지 않는다. */
public interface ContributionMarginPaymentApprovalSourcePort {

    /** 승인 시각, 결제 ID 순으로 모두 읽는다. 여러 번에 나눠 읽으므로 그 사이에 커밋된 승인은 빠질 수 있다. 상한을 넘으면 실패한다. */
    List<Reference> findApprovals(Query query);

    record Reference(long orderId, long paymentId, Instant approvedAt, CurrencyCode currency) {
    }
}
