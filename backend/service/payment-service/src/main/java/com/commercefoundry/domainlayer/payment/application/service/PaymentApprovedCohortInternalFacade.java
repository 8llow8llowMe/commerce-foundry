package com.commercefoundry.domainlayer.payment.application.service;

import com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.response.PaymentApprovedCohortResponse;
import com.commercefoundry.domainlayer.payment.adapter.in.internal.presenter.PaymentApprovedCohortInternalPresenter;
import com.commercefoundry.domainlayer.payment.application.command.PaymentApprovedCohortQuery;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentErrorCode;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentException;
import com.commercefoundry.domainlayer.payment.application.port.in.PaymentApprovedCohortInternalUseCase;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentApprovedCohortProcessor;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Service
@RequiredArgsConstructor
public class PaymentApprovedCohortInternalFacade implements PaymentApprovedCohortInternalUseCase {

    private final PaymentApprovedCohortProcessor processor;
    private final PaymentApprovedCohortInternalPresenter presenter;

    @Override
    public PaymentApprovedCohortResponse read(List<Instant> from, List<Instant> to, List<String> currencies) {
        if (from.size() != 1 || to.size() != 1) {
            throw new PaymentException(PaymentErrorCode.PARAMETER_TYPE_INVALID);
        }
        var query = new PaymentApprovedCohortQuery(from.getFirst(), to.getFirst(), parseCurrency(currencies));
        try {
            return presenter.toResponse(processor.read(query));
        } catch (DataAccessException | TransactionException unavailable) {
            throw new PaymentException(PaymentErrorCode.APPROVED_COHORT_SOURCE_UNAVAILABLE, unavailable);
        }
    }

    private static CurrencyCode parseCurrency(List<String> currencies) {
        if (currencies == null) {
            return null;
        }
        if (currencies.size() != 1) {
            throw new PaymentException(PaymentErrorCode.PARAMETER_TYPE_INVALID);
        }
        try {
            return CurrencyCode.valueOf(currencies.getFirst());
        } catch (IllegalArgumentException invalid) {
            throw new PaymentException(PaymentErrorCode.PARAMETER_TYPE_INVALID);
        }
    }
}
