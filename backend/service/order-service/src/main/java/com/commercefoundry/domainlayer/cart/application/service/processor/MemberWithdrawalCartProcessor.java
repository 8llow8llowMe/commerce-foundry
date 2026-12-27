package com.commercefoundry.domainlayer.cart.application.service.processor;

import com.commercefoundry.domainlayer.cart.application.command.MemberWithdrawnCommand;
import com.commercefoundry.domainlayer.cart.application.port.out.CartAbandonmentMutationPort;
import com.commercefoundry.domainlayer.cart.application.port.out.CartItemRepositoryPort;
import com.commercefoundry.messaging.consume.ProcessedEventStore;
import com.commercefoundry.messaging.event.TopicNames;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 탈퇴한 회원의 장바구니 정리 (#1926). 장바구니 줄 · 맞춤 제작 입력 · 이탈 상태만 지우고 주문 · 결제 스냅숏 · 클레임은 건드리지 않는다.
 *
 * <p>장바구니 쓰기와 같은 회원별 회차 행을 먼저 잠근다 — 진행 중이던 담기가 커밋된 뒤에 지우므로 그 줄도 남지 않는다.
 * 지운 뒤 다른 기기의 만료 전 access 토큰으로 다시 담은 줄은 지우지 못한다({@code order-flow-guide.md} §2-1).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MemberWithdrawalCartProcessor {

    /** 이벤트 종류이자 컨슈머 그룹의 용도 토막. */
    private static final String EVENT_TYPE = "member-withdrawn";

    private final CartItemRepositoryPort cartItemRepositoryPort;
    private final CartAbandonmentMutationPort abandonment;
    private final ProcessedEventStore processedEventStore;
    private final TopicNames topicNames;
    private final Clock clock;

    @Transactional(propagation = Propagation.MANDATORY)
    public void clear(MemberWithdrawnCommand command) {
        String consumerGroup = topicNames.consumerGroup(EVENT_TYPE);
        if (processedEventStore.exists(consumerGroup, command.eventId())) {
            return;
        }
        abandonment.lockForMutation(command.memberId());
        int deletedItems = cartItemRepositoryPort.deleteAllByMemberId(command.memberId());
        abandonment.deleteState(command.memberId());
        processedEventStore.record(consumerGroup, command.eventId(), EVENT_TYPE, clock.instant());
        log.info("cart cleared for withdrawn member. memberId={}, deletedItems={}", command.memberId(), deletedItems);
    }
}
