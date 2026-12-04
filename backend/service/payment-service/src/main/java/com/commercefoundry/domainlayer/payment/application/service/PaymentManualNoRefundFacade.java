package com.commercefoundry.domainlayer.payment.application.service;

import com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.response.PaymentCancelVoidResponse;
import com.commercefoundry.domainlayer.payment.adapter.in.internal.presenter.PaymentInternalPresenter;
import com.commercefoundry.domainlayer.payment.application.port.in.PaymentManualNoRefundUseCase;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentManualNoRefundProcessor;
import com.commercefoundry.domainlayer.payment.domain.model.ManualNoRefundEvidence.Source;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PaymentManualNoRefundFacade implements PaymentManualNoRefundUseCase {
    private final PaymentManualNoRefundProcessor processor;
    private final PaymentInternalPresenter presenter;

    @Override
    public PaymentCancelVoidResponse seal(
        long paymentId, long orderId, long claimId, long amount, CurrencyCode currency, long actorId, Source source, String memo
    ) {
        return presenter.toVoidResponse(processor.seal(paymentId, orderId, claimId, Money.of(amount, currency), actorId, source, memo));
    }
}
