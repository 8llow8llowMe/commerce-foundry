package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationStreamSnapshotInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessageInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessagePageInfo;
import com.commercefoundry.domainlayer.conversation.application.model.MessageAudience;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventPublishPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationStreamTicketPort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamGrant;
import com.commercefoundry.domainlayer.guestsession.domain.model.GuestSessionIdentity;
import com.commercefoundry.global.properties.SupportStreamProperties;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 상담 실시간 연결 (#470 PR-1a, 설계 3~5) — 1회용 티켓 발급 · 소비, 순번 재구독, 커밋 뒤 이벤트 전달.
 *
 * <p><b>재구독</b>은 기존 커서 조회(소유자 확인 포함)를 그대로 쓴다 — 티켓을 받은 뒤 소유가 바뀌었으면 404 다. DB 가 정본이고, 실시간 전달은 최선 노력이다.
 */
@Component
@RequiredArgsConstructor
public class ConversationStreamProcessor {

    private static final int PAGE_SIZE = 100;
    /** 32바이트 난수의 base64url(패딩 없음) — 43자. */
    private static final Pattern TICKET = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ConversationProcessor conversationProcessor;
    private final ConversationMessageProcessor conversationMessageProcessor;
    private final ConversationStreamTicketPort ticketPort;
    private final ConversationEventPublishPort eventPublishPort;
    private final SupportStreamProperties properties;

    /** 소유를 확인한 대화의 티켓 — 호출한 쪽이 소유 확인을 끝낸 권한만 넘긴다. Redis 쓰기라 DB 트랜잭션 밖에서 부른다. */
    public String issue(ConversationStreamGrant grant) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        ticketPort.save(ticket, grant, properties.ticketTtl());
        return ticket;
    }

    /** 한 번만 쓸 수 있다. 형식이 아니거나 없거나 만료 · 이미 쓴 티켓이면 빈 값이다. */
    public Optional<ConversationStreamGrant> consume(String ticket) {
        if (ticket == null || !TICKET.matcher(ticket).matches()) {
            return Optional.empty();
        }
        return ticketPort.consume(ticket);
    }

    /** 소유 확인 시점의 대화 상태와 {@code afterSeq} 다음 메시지. 비회원 자격은 호출자가 같은 트랜잭션에서 검증한다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public ConversationStreamSnapshotInfo snapshot(ConversationStreamGrant grant, long afterSeq) {
        GuestSessionIdentity guest = grant.guest() ? new GuestSessionIdentity(grant.guestSessionId(), grant.guestExpiresAt()) : null;
        ConversationInfo conversation = guest == null ? conversationProcessor.getForMember(grant.conversationId(), grant.memberId())
            : conversationProcessor.getForGuest(grant.conversationId(), guest);
        List<MessageInfo> messages = new ArrayList<>();
        long cursor = Math.max(0, afterSeq);
        MessageAudience audience = grant.guest() ? MessageAudience.GUEST : MessageAudience.MEMBER;
        while (true) {
            MessagePageInfo page = conversationMessageProcessor.readOwnedPage(conversation, cursor, PAGE_SIZE, audience);
            for (MessageInfo message : page.messages()) {
                if (messages.size() == properties.snapshotMaxMessages()) {
                    return new ConversationStreamSnapshotInfo(conversation, messages, true);
                }
                messages.add(message);
            }
            if (!page.hasNext()) {
                return new ConversationStreamSnapshotInfo(conversation, messages, false);
            }
            cursor = page.nextCursor();
        }
    }

    /** 새로 저장한 메시지 · 바뀐 상태를 커밋 뒤 전달한다 — 롤백되면 나가지 않는다. 트랜잭션이 없으면(이미 커밋됨) 바로 전달한다. */
    public void publishAfterCommit(ConversationStreamEvent event) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            eventPublishPort.publish(event);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                eventPublishPort.publish(event);
            }
        });
    }

    /**
     * 커밋을 기다릴 것이 없는 신호를 바로 전달한다 — 먼저 보낸 답변 조각의 폐기(#222), 커밋이 끝난 뒤의 탈퇴 종료 상태(#1932).
     * 트랜잭션 안에서 저장한 사실은 {@link #publishAfterCommit} 으로만 보낸다.
     */
    public void publishNow(ConversationStreamEvent event) {
        eventPublishPort.publish(event);
    }

    /** 탈퇴한 회원의 실시간 연결을 모든 인스턴스에서 끊는다(#1932). 다른 인스턴스로 내보내지 못하면 예외가 난다. */
    public void disconnectMember(long memberId) {
        eventPublishPort.disconnectMember(memberId);
    }

    public static ConversationStreamEvent messageCreated(MessageInfo message) {
        return ConversationStreamEvent.messageCreated(message.conversationId(), message.id(), message.seq(), message.authorType(), message.status(),
            message.content());
    }

    public static ConversationStreamEvent shipmentAnswerCreated(MessageInfo message) {
        return ConversationStreamEvent.shipmentAnswerCreated(message.conversationId(), message.id(), message.seq(), message.status(), message.content());
    }

    public static ConversationStreamEvent faqAnswerCreated(MessageInfo message) {
        return ConversationStreamEvent.faqAnswerCreated(message.conversationId(), message.id(), message.seq(), message.status(), message.content());
    }

    public static ConversationStreamEvent catalogAnswerCreated(MessageInfo message) {
        return ConversationStreamEvent.catalogAnswerCreated(message.conversationId(), message.id(), message.seq(), message.status(), message.content());
    }

    public static ConversationStreamEvent statusChanged(ConversationInfo conversation) {
        return ConversationStreamEvent.statusChanged(conversation.id(), conversation.status(), conversation.lastSeq());
    }
}
