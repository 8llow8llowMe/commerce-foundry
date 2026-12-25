package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.model.HandoffRequestedWindow;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationAdminDetailInfo;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationAdminSummaryInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessageInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessagePageInfo;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRepositoryPort;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationTransitionException;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 어드민 상담 큐 · 상세 · 본인 수락 · 상태 변경(#471 A2). 메서드마다 자기 트랜잭션을 연다 — Facade 가 낙관 충돌 재시도를 새 트랜잭션으로 하도록.
 *
 * <p>목록의 페이지와 전체 건수, 상세의 요약 · 처리 이력 · 직전 대화는 각 요청에서 같은 스냅샷으로 읽는다.
 *
 * <p>대화 행을 잠그지 않는다. 조회 → 도메인 전이 → @Version 저장으로 동시 수락의 승패를 가르고, 전이 기록은 같은 트랜잭션에 쓴다.
 * 고객 글이 쓰일 때마다 version 이 오르므로 어드민이 기대 버전을 보내지 않는다.
 */
@Component
@RequiredArgsConstructor
@Transactional
public class ConversationAdminProcessor {
    private final ConversationRepositoryPort conversations;
    private final ConversationEventRepositoryPort events;
    private final SnowflakeIdGenerator ids;
    private final ConversationMessageProcessor messages;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<ConversationAdminSummaryInfo> list(ConversationStatus status, Long assigneeMemberId, int page, int size,
                                                  HandoffRequestedWindow handoffWindow, InquiryCategory category, InquiryUrgency urgency) {
        Objects.requireNonNull(status);
        if (page < 0 || size < 1 || size > 100) {
            throw new ConversationException(ConversationErrorCode.INVALID_REQUEST);
        }
        return conversations.findAdminPage(status, assigneeMemberId, page, size, handoffWindow, category, urgency)
            .map(ConversationAdminSummaryInfo::from);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ConversationAdminDetailInfo get(long id) {
        Conversation conversation = find(id);
        return new ConversationAdminDetailInfo(ConversationAdminSummaryInfo.from(conversation),
            events.findByConversationId(id).stream().map(ConversationAdminDetailInfo.Event::from).toList(),
            findPrevious(conversation).map(ConversationAdminSummaryInfo::from).orElse(null));
    }

    /** 상담 메시지 읽기(#471 A3) — 고객 쪽과 같은 커서 규칙, 본문은 저장 때 이미 마스킹돼 있다. */
    @Transactional(readOnly = true)
    public MessagePageInfo messages(long id, long afterSeq, int size) {
        return messages.getForAdmin(id, afterSeq, size);
    }

    /** 담당 상담원 메시지 저장 또는 재생(#471 A3). 트랜잭션은 이 메서드가 연다. */
    public MessageInfo sendMessage(long id, long agentMemberId, String key, String content) {
        return messages.appendForAgent(id, agentMemberId, key, content);
    }

    /** 대기 중 대화를 본인이 맡는다. 이미 본인이 맡은 대화는 무변경, 그 밖의 대기 아닌 대화는 409 SUPPORT_021. */
    public ConversationAdminSummaryInfo assign(long id, long adminMemberId, Instant now) {
        Conversation conversation = find(id);
        if (conversation.status() == ConversationStatus.HUMAN_ACTIVE && Objects.equals(conversation.assigneeMemberId(), adminMemberId)) {
            return ConversationAdminSummaryInfo.from(conversation);
        }
        if (conversation.status() != ConversationStatus.WAITING_AGENT) {
            throw new ConversationException(ConversationErrorCode.ALREADY_TAKEN);
        }
        return apply(conversation.assign(adminMemberId, now));
    }

    /** 지정 배정이 기준으로 삼는 상태. auth 조회 전에 트랜잭션을 닫는다. */
    @Transactional(readOnly = true)
    public AssignmentState assignmentState(long id) {
        return AssignmentState.from(find(id));
    }

    public ConversationAdminSummaryInfo assignTo(long id, long assigneeMemberId, long actor, AssignmentState expected, Instant now) {
        Conversation conversation = find(id);
        if (!expected.equals(AssignmentState.from(conversation))) {
            throw new ConversationException(ConversationErrorCode.ALREADY_TAKEN);
        }
        if (conversation.status() == ConversationStatus.HUMAN_ACTIVE && Objects.equals(conversation.assigneeMemberId(), assigneeMemberId)) {
            return ConversationAdminSummaryInfo.from(conversation);
        }
        try {
            return apply(conversation.assignTo(actor, assigneeMemberId, now));
        } catch (ConversationTransitionException exception) {
            throw new ConversationException(ConversationErrorCode.ALREADY_TAKEN);
        }
    }

    public record AssignmentState(ConversationStatus status, Long assigneeMemberId, Instant handoffRequestedAt) {
        private static AssignmentState from(Conversation conversation) {
            return new AssignmentState(conversation.status(), conversation.assigneeMemberId(), conversation.handoffRequestedAt());
        }
    }

    /** 실제 전이만 반환한다. 같은 상태 재요청은 무변경, 표 밖은 409 SUPPORT_020. */
    public Optional<ConversationAdminSummaryInfo> changeStatus(long id, ConversationStatus target, long adminMemberId, Instant now) {
        Conversation conversation = find(id);
        if (conversation.status() == target) {
            return Optional.empty();
        }
        try {
            return Optional.of(switch (target) {
                case RESOLVED -> apply(conversation.resolve(adminMemberId, now));
                case CLOSED -> apply(conversation.close(adminMemberId, now));
                default -> throw new ConversationException(ConversationErrorCode.INVALID_REQUEST);
            });
        } catch (ConversationTransitionException exception) {
            throw new ConversationException(ConversationErrorCode.TRANSITION_NOT_ALLOWED);
        }
    }

    private ConversationAdminSummaryInfo apply(Conversation.Transition transition) {
        Conversation saved = conversations.saveAndFlush(transition.conversation());
        events.append(ids.generateId(), transition.event());
        return ConversationAdminSummaryInfo.from(saved);
    }

    /** 같은 소유자의 직전 대화(#1783). 회원과 비회원 세션은 아이디 숫자가 같아도 다른 고객이라 칸을 섞지 않는다. */
    private Optional<Conversation> findPrevious(Conversation conversation) {
        return conversation.memberId() != null
            ? conversations.findPreviousByMemberId(conversation.memberId(), conversation.id())
            : conversations.findPreviousByGuestSessionId(conversation.guestSessionId(), conversation.id());
    }

    private Conversation find(long id) {
        return conversations.findById(id).orElseThrow(() -> new ConversationException(ConversationErrorCode.NOT_FOUND));
    }
}
