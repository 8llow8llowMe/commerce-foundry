package com.commercefoundry.domainlayer.payment.application.service;

import com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.response.ManualRefundReconciliationResponse;
import com.commercefoundry.domainlayer.payment.adapter.in.internal.presenter.ManualRefundReconciliationInternalPresenter;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentErrorCode;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentException;
import com.commercefoundry.domainlayer.payment.application.port.in.ManualRefundReconciliationInternalUseCase;
import com.commercefoundry.domainlayer.payment.application.service.processor.ManualRefundReconciliationProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Service
@RequiredArgsConstructor
public class ManualRefundReconciliationInternalFacade implements ManualRefundReconciliationInternalUseCase {

    private final ManualRefundReconciliationProcessor processor;
    private final ManualRefundReconciliationInternalPresenter presenter;

    @Override
    public ManualRefundReconciliationResponse candidates(long afterClaimId, Long upperClaimId, int size) {
        if (upperClaimId == null ? afterClaimId != 0 : afterClaimId > upperClaimId) {
            throw new PaymentException(PaymentErrorCode.MANUAL_REFUND_CURSOR_INVALID);
        }
        try {
            return presenter.toResponse(processor.candidates(afterClaimId, upperClaimId, size));
        } catch (DataAccessException | TransactionException exception) {
            throw new PaymentException(PaymentErrorCode.MANUAL_REFUND_CANDIDATES_UNAVAILABLE, exception);
        }
    }
}
