package com.commercefoundry.domainlayer.order.application.service;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.RepeatedCancellationMemberInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.RepeatedCancellationMemberInternalPresenter;
import com.commercefoundry.domainlayer.order.application.command.RepeatedCancellationMemberQuery;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.in.RepeatedCancellationMemberInternalUseCase;
import com.commercefoundry.domainlayer.order.application.port.in.RepeatedCancellationMemberUseCase;
import jakarta.persistence.PersistenceException;
import java.time.Clock;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/**
 * 입력 범위를 원천 조회 전에 400 {@code ORDER_082} 로 막고, 조회 · 트랜잭션 실패를 정상 빈 결과와 구분되는 503 {@code ORDER_083} 으로 낸다.
 * 원인 메시지는 응답에 싣지 않고, 로그는 도메인 핸들러가 코드와 원인 예외 타입만 남긴다.
 */
@Service
@RequiredArgsConstructor
public class RepeatedCancellationMemberInternalFacade implements RepeatedCancellationMemberInternalUseCase {

    private final RepeatedCancellationMemberUseCase source;
    private final RepeatedCancellationMemberInternalPresenter presenter;
    private final Clock clock;

    @Override
    public RepeatedCancellationMemberInternalResponse read(Instant fromInclusive, Instant cutoffExclusive, int minOrders, long afterMemberId, int limit) {
        var query = validatedQuery(fromInclusive, cutoffExclusive, minOrders, afterMemberId, limit);
        try {
            return presenter.toResponse(source.read(query));
        } catch (DataAccessException | TransactionException | PersistenceException exception) {
            throw new OrderException(OrderErrorCode.REPEATED_CANCELLATION_MEMBER_QUERY_UNAVAILABLE, exception);
        }
    }

    private RepeatedCancellationMemberQuery validatedQuery(Instant fromInclusive, Instant cutoffExclusive, int minOrders, long afterMemberId, int limit) {
        RepeatedCancellationMemberQuery query;
        try {
            query = new RepeatedCancellationMemberQuery(fromInclusive, cutoffExclusive, minOrders, afterMemberId, limit);
        } catch (IllegalArgumentException exception) {
            throw new OrderException(OrderErrorCode.REPEATED_CANCELLATION_MEMBER_QUERY_INVALID, exception);
        }
        if (query.cutoffExclusive().isAfter(clock.instant())) {
            throw new OrderException(OrderErrorCode.REPEATED_CANCELLATION_MEMBER_QUERY_INVALID);
        }
        return query;
    }
}
