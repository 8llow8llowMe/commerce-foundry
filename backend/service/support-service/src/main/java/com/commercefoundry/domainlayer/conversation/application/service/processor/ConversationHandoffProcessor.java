package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessageAppendInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessageInfo;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationHandoffEventPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRepositoryPort;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationTransitionException;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReason;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReasonDetail;
import com.commercefoundry.domainlayer.guestsession.domain.model.GuestSessionIdentity;
import com.commercefoundry.global.properties.SupportStoreProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.util.Optional;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 고객 · 비회원의 상담원 이관 요청과 취소(#471). 대화 행을 잠근 뒤 판정하고, 전이 저장(@Version)과 전이 기록을 호출자 트랜잭션 하나에 쓴다.
 *
 * <p>판정 순서: 소유(남의 대화 404) → 이미 목표 쪽 상태면 무변경 → 표 밖 상태 409 SUPPORT_020 → (요청만) 비회원 플래그 409 SUPPORT_022 → 전이.
 */
@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class ConversationHandoffProcessor {
    private final ConversationRepositoryPort conversations;
    private final ConversationEventRepositoryPort events;
    private final ConversationHandoffEventPort handoffEvents;
    private final SupportStoreProperties store;
    private final SnowflakeIdGenerator ids;
    private final Clock clock;

    public HandoffRequestResult requestForMember(long id, long memberId) {
        return request(lockForMember(id, memberId), ConversationActorType.CUSTOMER);
    }

    public HandoffRequestResult requestForGuest(long id, GuestSessionIdentity guest) {
        return request(lockForGuest(id, guest), ConversationActorType.GUEST);
    }

    /** 자동 답변 장애 이관을 받을 수 있는 대화인지. 비회원은 비회원 이관이 켜진 쇼핑몰만 — {@link #requestForInquiry} 와 같은 기준이다. */
    public boolean acceptsAutomationFailure(Conversation conversation) {
        return conversation.guestSessionId() == null || store.guestHandoff();
    }

    /** 호출자가 잠근 대화에서 자동 답변을 마칠 수 없을 때의 시스템 이관. 비회원 대화면 호출자가 {@link #acceptsAutomationFailure} 를 먼저 확인한다. */
    public ConversationInfo requestForAutomationFailure(Conversation conversation) {
        return apply(conversation, current -> current.requestHandoff(ConversationActorType.SYSTEM, HandoffReason.AI_FAILURE, null, clock.instant()));
    }

    /**
     * 새 고객 메시지를 저장한 트랜잭션에서만 판정한다. 이관과 알림도 같은 트랜잭션에 기록한다. 자동 답변(FAQ 판정 · 공개 근거 · 배송 조회)보다 먼저 돈다.
     * 저장(마스킹) 본문의 규칙 분류와 마스킹 전 원문의 민감 정보 판정({@link MessageAppendInfo#sensitiveContent()}) 중 하나라도 사람 검토면 AI_DECISION 으로 올린다.
     * 이관 사유는 진입 경로 3종으로 고정이고, 왜 사람 검토인지는 세부 사유 코드 하나만 전이 기록에 남긴다(#1783). 본문 · 일치 구간은 남기지 않는다.
     */
    public Optional<ConversationInfo> requestForInquiry(Long memberId, GuestSessionIdentity guest, MessageAppendInfo write) {
        MessageInfo source = write.message();
        if (guest != null && !store.guestHandoff()) {
            return Optional.empty();
        }
        HandoffReasonDetail detail = detailOf(write);
        if (detail == null) {
            return Optional.empty();
        }
        Conversation conversation = guest == null ? lockForMember(source.conversationId(), memberId)
            : lockForGuest(source.conversationId(), guest);
        if (conversation.status() != ConversationStatus.AI_ACTIVE || conversation.lastSeq() != source.seq()) {
            return Optional.empty();
        }
        return Optional.of(apply(conversation,
            current -> current.requestHandoff(ConversationActorType.SYSTEM, HandoffReason.AI_DECISION, detail, clock.instant())));
    }

    public ConversationInfo cancelForMember(long id, long memberId) {
        return cancel(lockForMember(id, memberId), ConversationActorType.CUSTOMER);
    }

    public ConversationInfo cancelForGuest(long id, GuestSessionIdentity guest) {
        return cancel(lockForGuest(id, guest), ConversationActorType.GUEST);
    }

    private HandoffRequestResult request(Conversation conversation, ConversationActorType actor) {
        ConversationStatus status = conversation.status();
        if (status == ConversationStatus.WAITING_AGENT || status == ConversationStatus.HUMAN_ACTIVE) {
            return new HandoffRequestResult(ConversationInfo.from(conversation), false);
        }
        if (status != ConversationStatus.AI_ACTIVE) {
            throw new ConversationException(ConversationErrorCode.TRANSITION_NOT_ALLOWED);
        }
        if (actor == ConversationActorType.GUEST && !store.guestHandoff()) {
            throw new ConversationException(ConversationErrorCode.GUEST_HANDOFF_DISABLED);
        }
        var waiting = apply(conversation, current -> current.requestHandoff(actor, HandoffReason.CUSTOMER_REQUEST, null, clock.instant()));
        return new HandoffRequestResult(waiting, true);
    }

    public record HandoffRequestResult(ConversationInfo conversation, boolean transitioned) {
    }

    private ConversationInfo cancel(Conversation conversation, ConversationActorType actor) {
        ConversationStatus status = conversation.status();
        if (status == ConversationStatus.AI_ACTIVE) {
            return ConversationInfo.from(conversation);
        }
        if (status != ConversationStatus.WAITING_AGENT) {
            throw new ConversationException(ConversationErrorCode.TRANSITION_NOT_ALLOWED);
        }
        return apply(conversation, current -> current.cancelHandoff(actor, clock.instant()));
    }

    private ConversationInfo apply(Conversation conversation, Function<Conversation, Conversation.Transition> transition) {
        Conversation.Transition result;
        try {
            result = transition.apply(conversation);
        } catch (ConversationTransitionException exception) {
            throw new ConversationException(ConversationErrorCode.TRANSITION_NOT_ALLOWED);
        }
        Conversation saved = conversations.saveAndFlush(result.conversation());
        long eventId = ids.generateId();
        events.append(eventId, result.event());
        if (result.event().kind() == ConversationEventKind.HANDOFF_REQUESTED) {
            // 같은 트랜잭션의 outbox 행 — 전이 · 기록 · 알림이 함께 커밋 · 롤백된다(#471-B)
            handoffEvents.handoffRequested(eventId, result.event());
        }
        return ConversationInfo.from(saved);
    }

    /** 원문에서만 드러난 민감 정보도 저장 본문의 {@code [SECRET]} 과 같은 순위다 — 사고만 앞선다. 사람 검토가 아니면 null. */
    private static HandoffReasonDetail detailOf(MessageAppendInfo write) {
        HandoffReasonDetail stored = InquiryClassifier.classify(write.message().content()).detail();
        return write.sensitiveContent() && stored != HandoffReasonDetail.INCIDENT ? HandoffReasonDetail.SENSITIVE_INFO : stored;
    }

    private Conversation lockForMember(long id, long memberId) {
        if (memberId <= 0) {
            throw new ConversationException(ConversationErrorCode.INVALID_OWNER);
        }
        return conversations.findByIdAndMemberIdForUpdate(id, memberId).orElseThrow(ConversationHandoffProcessor::missing);
    }

    private Conversation lockForGuest(long id, GuestSessionIdentity guest) {
        return conversations.findByIdAndGuestSessionIdForUpdate(id, guest.id()).orElseThrow(ConversationHandoffProcessor::missing);
    }

    private static ConversationException missing() {
        return new ConversationException(ConversationErrorCode.NOT_FOUND);
    }
}
