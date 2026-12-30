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
    public PaymentApprovedCohortResponse read(
        List<Instant> from, List<Instant> to, List<String> currencies,
        List<Instant> afterApprovedAt, List<Long> afterPaymentId
    ) {
        var query = new PaymentApprovedCohortQuery(single(from), single(to), parseCurrency(single(currencies)), single(afterApprovedAt), single(afterPaymentId));
        try {
            return presenter.toResponse(processor.read(query));
        } catch (DataAccessException | TransactionException unavailable) {
            throw new PaymentException(PaymentErrorCode.APPROVED_COHORT_SOURCE_UNAVAILABLE, unavailable);
        }
    }

    /** 같은 파라미터를 여러 번 보내면 어느 값으로 읽을지 정할 수 없어 거절한다. */
    private static <T> T single(List<T> values) {
        if (values == null) {
            return null;
        }
        if (values.size() != 1) {
            throw new PaymentException(PaymentErrorCode.PARAMETER_TYPE_INVALID);
        }
        return values.getFirst();
    }

    private static CurrencyCode parseCurrency(String currency) {
        if (currency == null) {
            return null;
        }
        try {
            return CurrencyCode.valueOf(currency);
        } catch (IllegalArgumentException invalid) {
            throw new PaymentException(PaymentErrorCode.PARAMETER_TYPE_INVALID);
        }
    }
}
