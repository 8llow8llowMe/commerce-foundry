package com.commercefoundry.domainlayer.order.application.service;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.MemberOrderObservationInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.MemberOrderObservationInternalPresenter;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.in.MemberOrderObservationInternalUseCase;
import com.commercefoundry.domainlayer.order.application.service.processor.MemberOrderObservationProcessor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/**
 * 회원 범위 주문 · 클레임 상태 관측 (#884 BE-2). DB 조회 · 트랜잭션 실패는 503 {@code ORDER_071} 로 바꾼다 — 관측 불가를 0 건으로 보이지 않게.
 * 원인 메시지 · 회원 아이디는 남기지 않고 예외 타입만 남긴다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemberOrderObservationInternalFacade implements MemberOrderObservationInternalUseCase {

    private final MemberOrderObservationProcessor processor;
    private final MemberOrderObservationInternalPresenter presenter;

    @Override
    public MemberOrderObservationInternalResponse observe(long memberId) {
        // 트랜잭션 밖에서 감싸 Processor 프록시의 시작 · 커밋 실패(스냅숏 트랜잭션 타임아웃 포함)도 같은 오류로 바꾼다.
        try {
            return presenter.toResponse(processor.observe(memberId));
        } catch (DataAccessException | TransactionException exception) {
            OrderErrorCode errorCode = OrderErrorCode.MEMBER_ORDER_OBSERVATION_UNAVAILABLE;
            log.warn("member order observation failed. code={}, causeType={}", errorCode.getCode(), exception.getClass().getSimpleName());
            throw new OrderException(errorCode);
        }
    }
}
