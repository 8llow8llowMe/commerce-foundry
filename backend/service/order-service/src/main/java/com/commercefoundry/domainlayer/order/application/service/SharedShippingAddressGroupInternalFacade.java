package com.commercefoundry.domainlayer.order.application.service;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.SharedShippingAddressGroupInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.SharedShippingAddressGroupInternalPresenter;
import com.commercefoundry.domainlayer.order.application.command.SharedShippingAddressGroupQuery;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.in.SharedShippingAddressGroupInternalUseCase;
import com.commercefoundry.domainlayer.order.application.port.in.SharedShippingAddressGroupUseCase;
import jakarta.persistence.PersistenceException;
import java.time.Clock;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/**
 * 입력 범위를 원천 조회 전에 400 {@code ORDER_086} 로 막고, 조회 · 트랜잭션 실패를 정상 빈 결과와 구분되는 503 {@code ORDER_087} 으로 낸다.
 * 원인 메시지는 응답에 싣지 않고, 로그는 도메인 핸들러가 코드와 원인 예외 타입만 남긴다.
 */
@Service
@RequiredArgsConstructor
public class SharedShippingAddressGroupInternalFacade implements SharedShippingAddressGroupInternalUseCase {

    private final SharedShippingAddressGroupUseCase source;
    private final SharedShippingAddressGroupInternalPresenter presenter;
    private final Clock clock;

    @Override
    public SharedShippingAddressGroupInternalResponse read(Instant fromInclusive, Instant cutoffExclusive, int minMembers, long afterOrderId, int limit) {
        var query = validatedQuery(fromInclusive, cutoffExclusive, minMembers, afterOrderId, limit);
        try {
            return presenter.toResponse(source.read(query));
        } catch (DataAccessException | TransactionException | PersistenceException exception) {
            throw new OrderException(OrderErrorCode.SHARED_SHIPPING_ADDRESS_GROUP_QUERY_UNAVAILABLE, exception);
        }
    }

    private SharedShippingAddressGroupQuery validatedQuery(Instant fromInclusive, Instant cutoffExclusive, int minMembers, long afterOrderId, int limit) {
        SharedShippingAddressGroupQuery query;
        try {
            query = new SharedShippingAddressGroupQuery(fromInclusive, cutoffExclusive, minMembers, afterOrderId, limit);
        } catch (IllegalArgumentException exception) {
            throw new OrderException(OrderErrorCode.SHARED_SHIPPING_ADDRESS_GROUP_QUERY_INVALID, exception);
        }
        if (query.cutoffExclusive().isAfter(clock.instant())) {
            throw new OrderException(OrderErrorCode.SHARED_SHIPPING_ADDRESS_GROUP_QUERY_INVALID);
        }
        return query;
    }
}
