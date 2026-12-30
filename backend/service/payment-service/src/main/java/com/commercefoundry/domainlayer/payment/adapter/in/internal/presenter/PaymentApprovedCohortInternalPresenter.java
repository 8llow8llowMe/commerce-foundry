package com.commercefoundry.domainlayer.payment.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.response.PaymentApprovedCohortResponse;
import com.commercefoundry.domainlayer.payment.application.info.PaymentApprovedCohortInfo;
import org.springframework.stereotype.Component;

@Component
public class PaymentApprovedCohortInternalPresenter {

    public PaymentApprovedCohortResponse toResponse(PaymentApprovedCohortInfo info) {
        var query = info.query();
        var references = info.references().stream().map(reference -> new PaymentApprovedCohortResponse.Reference(
            Long.toString(reference.paymentId()), Long.toString(reference.orderId()), reference.approvedAt(), reference.currency())).toList();
        var next = info.next() == null ? null
            : new PaymentApprovedCohortResponse.Cursor(info.next().approvedAt(), Long.toString(info.next().paymentId()));
        return new PaymentApprovedCohortResponse(query.from(), query.to(), query.currency(), info.observedAt(), references, next);
    }
}
