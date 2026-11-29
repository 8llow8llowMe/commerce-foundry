package com.commercefoundry.domainlayer.order.application.service;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.ClaimRefundRecordingObservationInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.ClaimRefundRecordingObservationInternalPresenter;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.in.ClaimRefundRecordingObservationInternalUseCase;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimRefundRecordingFailureProcessor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/**
 * 환불 기록 연속 실패 관측 (#727). DB 조회 · 트랜잭션 실패는 503 {@code ORDER_061} 로 바꾼다 — 관측 불가를 0 건으로 보이지 않게.
 * 원인 메시지는 남기지 않고 예외 타입만 남긴다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClaimRefundRecordingObservationInternalFacade implements ClaimRefundRecordingObservationInternalUseCase {

    private final ClaimRefundRecordingFailureProcessor processor;
    private final ClaimRefundRecordingObservationInternalPresenter presenter;

    @Override
    public ClaimRefundRecordingObservationInternalResponse observe() {
        // 트랜잭션 밖에서 감싸 Processor 프록시의 시작 · 커밋 실패도 같은 오류로 바꾼다.
        try {
            return presenter.toResponse(processor.observe());
        } catch (DataAccessException | TransactionException exception) {
            OrderErrorCode errorCode = OrderErrorCode.CLAIM_REFUND_RECORDING_OBSERVATION_UNAVAILABLE;
            log.warn("claim refund recording observation failed. code={}, causeType={}", errorCode.getCode(), exception.getClass().getSimpleName());
            throw new OrderException(errorCode);
        }
    }
}
