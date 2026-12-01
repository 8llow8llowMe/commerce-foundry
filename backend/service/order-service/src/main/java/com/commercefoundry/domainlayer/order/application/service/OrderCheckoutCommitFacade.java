package com.commercefoundry.domainlayer.order.application.service;

import com.commercefoundry.domainlayer.cart.application.service.processor.CartAbandonmentProcessor;
import com.commercefoundry.domainlayer.order.application.command.OrderCreateCommand;
import com.commercefoundry.domainlayer.order.application.model.StockReservation;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderQuote;
import com.commercefoundry.domainlayer.order.domain.model.OrderRequest;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 원격 선점이 끝난 뒤 주문 저장과 카트 회차 중단을 같은 짧은 DB 트랜잭션에 둔다. */
@Service
@RequiredArgsConstructor
public class OrderCheckoutCommitFacade {

    private final CartAbandonmentProcessor cartAbandonmentProcessor;
    private final OrderProcessor orderProcessor;

    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 5)
    public Order commit(long memberId, OrderRequest request, OrderCreateCommand command, OrderQuote quote,
        StockReservation reservation, Optional<UUID> expectedCartGeneration) {
        // 잠금 대기 뒤 Processor에서 기존 선점·lease 시각을 검사한다. 저장 실패 시 이 표식도 롤백된다.
        expectedCartGeneration.ifPresent(generation -> cartAbandonmentProcessor.invalidateForCheckout(memberId, generation));
        return orderProcessor.create(memberId, request, command, quote, reservation);
    }
}
