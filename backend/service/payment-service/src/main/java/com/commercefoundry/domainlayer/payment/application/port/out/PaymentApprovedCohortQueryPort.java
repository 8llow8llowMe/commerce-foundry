package com.commercefoundry.domainlayer.payment.application.port.out;

import com.commercefoundry.domainlayer.payment.application.command.PaymentApprovedCohortQuery;
import com.commercefoundry.domainlayer.payment.application.port.out.query.PaymentApprovedReferenceQueryResult;
import java.util.List;

/** 결제 원장 한 문장의 읽기 시점에 보이는 정상 승인 참조다. */
public interface PaymentApprovedCohortQueryPort {

    List<PaymentApprovedReferenceQueryResult> findReferences(PaymentApprovedCohortQuery query, int limit);
}
