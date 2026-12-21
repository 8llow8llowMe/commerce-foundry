package com.commercefoundry.domainlayer.paymentobservation.application.service;

import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentUnknownCandidateProcessor;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownCandidates;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownCandidates.Cursor;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownReason;
import com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.dto.response.PaymentUnknownCandidateResponse;
import com.commercefoundry.domainlayer.paymentobservation.adapter.in.internal.presenter.PaymentUnknownCandidateInternalPresenter;
import com.commercefoundry.domainlayer.paymentobservation.application.command.PaymentUnknownCandidateQuery;
import com.commercefoundry.domainlayer.paymentobservation.application.exception.PaymentObservationErrorCode;
import com.commercefoundry.domainlayer.paymentobservation.application.exception.PaymentObservationException;
import com.commercefoundry.domainlayer.paymentobservation.application.info.PaymentUnknownCandidateInfo;
import com.commercefoundry.domainlayer.paymentobservation.application.port.in.PaymentUnknownCandidateInternalUseCase;
import java.time.Clock;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/**
 * operations-service 가 결과 미확정 결제 후보를 읽는다 (#224). 결제 상태 변경 · PG 호출 · outbox 가 없다.
 * 트랜잭션은 payment Processor 의 짧은 읽기 트랜잭션이고, 이 Facade 는 그 밖에서 시작 · 질의 · 커밋 실패를 고정 503 으로 번역한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentUnknownCandidateInternalFacade implements PaymentUnknownCandidateInternalUseCase {

    private final PaymentUnknownCandidateProcessor processor;
    private final PaymentUnknownCandidateInternalPresenter presenter;
    private final Clock clock;

    @Override
    public PaymentUnknownCandidateResponse findUnknownCandidates(
        Instant fromInclusive, Instant cutoffExclusive, int limit, Instant afterApprovalStartedAt, Long afterPaymentId, boolean emptyCursorParameter
    ) {
        if (emptyCursorParameter) {
            throw new PaymentObservationException(PaymentObservationErrorCode.UNKNOWN_CANDIDATE_QUERY_INVALID);
        }
        var query = validatedQuery(fromInclusive, cutoffExclusive, limit, afterApprovalStartedAt, afterPaymentId);
        var after = query.afterPaymentId() == null ? null : new Cursor(query.afterApprovalStartedAt(), query.afterPaymentId());
        PaymentUnknownCandidates candidates;
        // 시작 · 커밋 실패까지 번역하려고 Processor 프록시 호출 전체를 트랜잭션 밖에서 감싼다. 원인은 싣지 않는다(원문 · 행 값 비노출).
        try {
            candidates = processor.findUnknownCandidates(query.fromInclusive(), query.cutoffExclusive(), query.limit(), after);
        } catch (DataAccessException | TransactionException exception) {
            var errorCode = PaymentObservationErrorCode.OBSERVATION_UNAVAILABLE;
            log.warn("payment unknown candidate query failed. code={}, causeType={}", errorCode.getCode(), exception.getClass().getSimpleName());
            throw new PaymentObservationException(errorCode);
        }
        return presenter.toResponse(new PaymentUnknownCandidateInfo(candidates.candidates().stream()
            .map(candidate -> new PaymentUnknownCandidateInfo.Candidate(candidate.paymentId(), candidate.approvalStartedAt(), toReason(candidate.reason())))
            .toList(), candidates.truncated()));
    }

    private PaymentUnknownCandidateQuery validatedQuery(
        Instant fromInclusive, Instant cutoffExclusive, int limit, Instant afterApprovalStartedAt, Long afterPaymentId
    ) {
        PaymentUnknownCandidateQuery query;
        try {
            query = new PaymentUnknownCandidateQuery(fromInclusive, cutoffExclusive, limit, afterApprovalStartedAt, afterPaymentId);
        } catch (IllegalArgumentException invalid) {
            throw new PaymentObservationException(PaymentObservationErrorCode.UNKNOWN_CANDIDATE_QUERY_INVALID);
        }
        if (query.cutoffExclusive().isAfter(clock.instant())) {
            throw new PaymentObservationException(PaymentObservationErrorCode.UNKNOWN_CANDIDATE_QUERY_INVALID);
        }
        return query;
    }

    /** default 를 두지 않는다 — 결제 쪽 사유가 늘면 컴파일이 깨져 응답 코드 목록(계약)을 먼저 정하게 한다. */
    private static PaymentUnknownCandidateInfo.Reason toReason(PaymentUnknownReason reason) {
        return switch (reason) {
            case TIMEOUT -> PaymentUnknownCandidateInfo.Reason.TIMEOUT;
            case SERVER_ERROR -> PaymentUnknownCandidateInfo.Reason.SERVER_ERROR;
            case ALREADY_PROCESSED -> PaymentUnknownCandidateInfo.Reason.ALREADY_PROCESSED;
            case CONTRACT -> PaymentUnknownCandidateInfo.Reason.CONTRACT;
            case APPROVAL_MISMATCH -> PaymentUnknownCandidateInfo.Reason.APPROVAL_MISMATCH;
            case STALE_IN_PROGRESS -> PaymentUnknownCandidateInfo.Reason.STALE_IN_PROGRESS;
            case MANUAL_REVIEW -> PaymentUnknownCandidateInfo.Reason.MANUAL_REVIEW;
        };
    }
}
