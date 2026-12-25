package com.commercefoundry.domainlayer.paymentobservation.application.service;

import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentApprovalOutcomeProcessor;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentApprovalOutcomes;
import com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.dto.response.PaymentApprovalOutcomeResponse;
import com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.presenter.PaymentApprovalOutcomeInternalPresenter;
import com.commercefoundry.domainlayer.paymentobservation.application.command.PaymentApprovalOutcomeQuery;
import com.commercefoundry.domainlayer.paymentobservation.application.exception.PaymentObservationErrorCode;
import com.commercefoundry.domainlayer.paymentobservation.application.exception.PaymentObservationException;
import com.commercefoundry.domainlayer.paymentobservation.application.info.PaymentApprovalOutcomeInfo;
import com.commercefoundry.domainlayer.paymentobservation.application.port.in.PaymentApprovalOutcomeInternalUseCase;
import java.time.Clock;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/**
 * operations-service 가 기간 안 결제 승인 결과를 통화별로 센다 (#224). 결제 상태 변경 · PG 호출 · outbox 가 없다.
 * 트랜잭션은 payment Processor 의 짧은 읽기 트랜잭션이고, 이 Facade 는 그 밖에서 시작 · 질의 · 커밋 실패를 고정 503 으로 번역한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentApprovalOutcomeInternalFacade implements PaymentApprovalOutcomeInternalUseCase {

    private final PaymentApprovalOutcomeProcessor processor;
    private final PaymentApprovalOutcomeInternalPresenter presenter;
    private final Clock clock;

    @Override
    public PaymentApprovalOutcomeResponse countApprovalOutcomes(Instant fromInclusive, Instant cutoffExclusive) {
        var query = validatedQuery(fromInclusive, cutoffExclusive);
        PaymentApprovalOutcomes outcomes;
        // 시작 · 커밋 실패까지 번역하려고 Processor 프록시 호출 전체를 트랜잭션 밖에서 감싼다. 원인은 싣지 않는다(원문 · 입력값 비노출).
        try {
            outcomes = processor.countOutcomes(query.fromInclusive(), query.cutoffExclusive());
        } catch (DataAccessException | TransactionException exception) {
            var errorCode = PaymentObservationErrorCode.OBSERVATION_UNAVAILABLE;
            log.warn("payment approval outcome query failed. code={}, causeType={}", errorCode.getCode(), exception.getClass().getSimpleName());
            throw new PaymentObservationException(errorCode);
        }
        return presenter.toResponse(new PaymentApprovalOutcomeInfo(outcomes.currencies().stream()
            .map(outcome -> new PaymentApprovalOutcomeInfo.CurrencyOutcome(
                outcome.currency(), outcome.failedOrderCount(), outcome.approvedOrderCount(), outcome.lastFailedAttemptAt()))
            .toList()));
    }

    private PaymentApprovalOutcomeQuery validatedQuery(Instant fromInclusive, Instant cutoffExclusive) {
        PaymentApprovalOutcomeQuery query;
        try {
            query = new PaymentApprovalOutcomeQuery(fromInclusive, cutoffExclusive);
        } catch (IllegalArgumentException invalid) {
            throw new PaymentObservationException(PaymentObservationErrorCode.APPROVAL_OUTCOME_QUERY_INVALID);
        }
        if (query.cutoffExclusive().isAfter(clock.instant())) {
            throw new PaymentObservationException(PaymentObservationErrorCode.APPROVAL_OUTCOME_QUERY_INVALID);
        }
        return query;
    }
}
