package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.command.MemberWithdrawnCommand;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.port.in.MemberWithdrawnEventUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationWithdrawalProcessor;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 회원 탈퇴 → 열린 상담 종료 · 실시간 연결 끊기(#1932). 트랜잭션은 Processor 의 종료 하나뿐이다 — 신호(WebSocket · Redis)는 커밋 뒤에 보낸다.
 *
 * <p>종료 실패만 올려 컨슈머가 다시 시도하게 한다. 신호는 최선 노력이라 실패해도 로그만 남기고 서로를 막지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class MemberWithdrawnEventFacade implements MemberWithdrawnEventUseCase {

    private final ConversationWithdrawalProcessor withdrawals;
    private final ConversationStreamProcessor streams;

    @Override
    public void closeConversation(MemberWithdrawnCommand command) {
        Optional<ConversationInfo> closed = withdrawals.close(command.memberId());
        closed.map(ConversationStreamProcessor::statusChanged)
            .ifPresent(event -> signal("STATUS_CHANGED", command.eventId(), () -> streams.publishNow(event)));
        // 닫은 상담이 없어도 보낸다 — 종료를 커밋한 직후 멈췄다 다시 받은 이벤트이거나, 이미 끝난 대화를 보고 있는 연결이 있을 수 있다
        signal("MEMBER_DISCONNECT", command.eventId(), () -> streams.disconnectMember(command.memberId()));
        log.info("conversations closed for withdrawn member. eventId={}, count={}", command.eventId(), closed.isPresent() ? 1 : 0);
    }

    private static void signal(String type, UUID eventId, Runnable delivery) {
        try {
            delivery.run();
        } catch (RuntimeException exception) {
            log.warn("SUPPORT_MEMBER_WITHDRAWN_SIGNAL_FAILED type={} eventId={} error={}", type, eventId, exception.getClass().getSimpleName());
        }
    }
}
