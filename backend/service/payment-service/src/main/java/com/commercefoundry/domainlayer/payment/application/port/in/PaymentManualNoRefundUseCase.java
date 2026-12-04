package com.commercefoundry.domainlayer.payment.application.port.in;

import com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.response.PaymentCancelVoidResponse;
import com.commercefoundry.domainlayer.payment.domain.model.ManualNoRefundEvidence.Source;
import com.commercefoundry.shared.commerce.CurrencyCode;

public interface PaymentManualNoRefundUseCase {
    PaymentCancelVoidResponse seal(long paymentId, long orderId, long claimId, long amount, CurrencyCode currency, long actorId, Source source, String memo);
}
