package com.commercefoundry.domainlayer.conversation.domain.model;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public record Conversation(long id, Long memberId, Long guestSessionId, ConversationLocale locale, ConversationChannel channel,
                           ConversationStatus status, long lastSeq, Long version, Long assigneeMemberId, HandoffReason handoffReason,
                           Instant handoffRequestedAt, InquiryCategory inquiryCategory, InquiryUrgency inquiryUrgency) {

    /** 허용 전이 표: 현재 상태 → 다음 상태 → 허용 행위자. 표 밖은 {@link ConversationTransitionException}. */
    private static final Map<ConversationStatus, Map<ConversationStatus, Set<ConversationActorType>>> TRANSITIONS = Map.of(
        ConversationStatus.AI_ACTIVE, Map.of(ConversationStatus.WAITING_AGENT,
            Set.of(ConversationActorType.CUSTOMER, ConversationActorType.GUEST, ConversationActorType.SYSTEM),
            ConversationStatus.RESOLVED, Set.of(ConversationActorType.CUSTOMER, ConversationActorType.GUEST),
            ConversationStatus.CLOSED, Set.of(ConversationActorType.SYSTEM)),
        ConversationStatus.WAITING_AGENT, Map.of(ConversationStatus.HUMAN_ACTIVE, Set.of(ConversationActorType.ADMIN),
            ConversationStatus.CLOSED, Set.of(ConversationActorType.ADMIN, ConversationActorType.SYSTEM),
            ConversationStatus.AI_ACTIVE, Set.of(ConversationActorType.CUSTOMER, ConversationActorType.GUEST)),
        ConversationStatus.HUMAN_ACTIVE, Map.of(ConversationStatus.HUMAN_ACTIVE, Set.of(ConversationActorType.ADMIN),
            ConversationStatus.RESOLVED, Set.of(ConversationActorType.ADMIN),
            ConversationStatus.CLOSED, Set.of(ConversationActorType.ADMIN, ConversationActorType.SYSTEM)),
        ConversationStatus.RESOLVED, Map.of(ConversationStatus.CLOSED, Set.of(ConversationActorType.SYSTEM)),
        ConversationStatus.CLOSED, Map.of());

    public Conversation {
        if (id <= 0 || (memberId == null) == (guestSessionId == null) || memberId != null && memberId <= 0
            || guestSessionId != null && guestSessionId <= 0 || lastSeq < 0 || assigneeMemberId != null && assigneeMemberId <= 0
            || (handoffReason == null) != (handoffRequestedAt == null) || (inquiryCategory == null) != (inquiryUrgency == null)) {
            throw new IllegalArgumentException("Invalid conversation state");
        }
        Objects.requireNonNull(locale);
        Objects.requireNonNull(channel);
        Objects.requireNonNull(status);
    }

    /** 이관 · 문의 분류 칸이 빈 대화용. */
    public Conversation(long id, Long memberId, Long guestSessionId, ConversationLocale locale, ConversationChannel channel,
                        ConversationStatus status, long lastSeq, Long version) {
        this(id, memberId, guestSessionId, locale, channel, status, lastSeq, version, null, null, null, null, null);
    }

    public static Conversation create(long id, Long memberId, Long guestSessionId, ConversationLocale locale) {
        return new Conversation(id, memberId, guestSessionId, locale, ConversationChannel.WEB, ConversationStatus.AI_ACTIVE, 0, null);
    }

    public static boolean isAllowed(ConversationStatus from, ConversationStatus to, ConversationActorType actorType) {
        return TRANSITIONS.getOrDefault(from, Map.of()).getOrDefault(to, Set.of()).contains(actorType);
    }

    public Conversation advanceSequence() {
        return new Conversation(id, memberId, guestSessionId, locale, channel, status, Math.addExact(lastSeq, 1), version, assigneeMemberId,
            handoffReason, handoffRequestedAt, inquiryCategory, inquiryUrgency);
    }

    /**
     * 새 고객 메시지의 분류를 쌓는다(#222). 긴급도는 대화 안에서 가장 높은 값이고 내려가지 않는다. 분류는 새 문의의 긴급도가 지금보다 낮지
     * 않으면 새 분류로 바꾸되, 구체적인 분류를 OTHER 로 덮지 않는다("배송 언제 와요" 뒤 "상담원 연결해 주세요" 는 DELIVERY 유지).
     * 지금 분류가 OTHER 면 긴급도와 관계없이 구체적인 분류로 바꾼다.
     */
    public Conversation recordInquiry(InquiryCategory category, InquiryUrgency urgency) {
        Objects.requireNonNull(category);
        Objects.requireNonNull(urgency);
        boolean first = inquiryUrgency == null;
        boolean replaces = first || category != InquiryCategory.OTHER
            && (inquiryCategory == InquiryCategory.OTHER || urgency.compareTo(inquiryUrgency) >= 0);
        InquiryCategory nextCategory = replaces ? category : inquiryCategory;
        InquiryUrgency nextUrgency = first || urgency.compareTo(inquiryUrgency) > 0 ? urgency : inquiryUrgency;
        if (nextCategory == inquiryCategory && nextUrgency == inquiryUrgency) {
            return this;
        }
        return new Conversation(id, memberId, guestSessionId, locale, channel, status, lastSeq, version, assigneeMemberId, handoffReason,
            handoffRequestedAt, nextCategory, nextUrgency);
    }

    /**
     * AI_ACTIVE → WAITING_AGENT. 고객(회원) · 비회원은 CUSTOMER_REQUEST, 시스템은 AI_DECISION · AI_FAILURE 만 쓴다.
     * 세부 사유는 AI_DECISION 이면 반드시 있고 그 밖에는 없다(#1783).
     * 비회원 허용 플래그 · 소유 확인은 Processor 몫이다.
     */
    public Transition requestHandoff(ConversationActorType actorType, HandoffReason reason, HandoffReasonDetail detail, Instant now) {
        Objects.requireNonNull(actorType);
        Objects.requireNonNull(reason);
        Objects.requireNonNull(now);
        boolean customerActor = actorType == ConversationActorType.CUSTOMER || actorType == ConversationActorType.GUEST;
        if (actorType != ConversationActorType.ADMIN && (customerActor != (reason == HandoffReason.CUSTOMER_REQUEST)
            || actorType == ConversationActorType.CUSTOMER && memberId == null
            || actorType == ConversationActorType.GUEST && guestSessionId == null)) {
            throw new IllegalArgumentException("Handoff actor and reason do not match");
        }
        if ((reason == HandoffReason.AI_DECISION) != (detail != null)) {
            throw new IllegalArgumentException("Handoff reason and detail do not match");
        }
        ensureAllowed(ConversationStatus.WAITING_AGENT, actorType);
        Long actorMemberId = actorType == ConversationActorType.CUSTOMER ? memberId : null;
        Conversation next = new Conversation(id, memberId, guestSessionId, locale, channel, ConversationStatus.WAITING_AGENT, lastSeq, version,
            null, reason, now, inquiryCategory, inquiryUrgency);
        return new Transition(next, new ConversationEvent(id, ConversationEventKind.HANDOFF_REQUESTED, status, next.status(), actorType,
            actorMemberId, null, reason, detail, now));
    }

    /**
     * WAITING_AGENT → AI_ACTIVE. 대기 중인 고객(회원) · 비회원이 이관 요청을 거둔다. 이관 사유 · 요청 시각을 비운다.
     * 소유 확인은 Processor 몫이다.
     */
    public Transition cancelHandoff(ConversationActorType actorType, Instant now) {
        Objects.requireNonNull(actorType);
        Objects.requireNonNull(now);
        if (actorType == ConversationActorType.CUSTOMER && memberId == null || actorType == ConversationActorType.GUEST && guestSessionId == null) {
            throw new IllegalArgumentException("Handoff cancel actor does not own the conversation");
        }
        ensureAllowed(ConversationStatus.AI_ACTIVE, actorType);
        Long actorMemberId = actorType == ConversationActorType.CUSTOMER ? memberId : null;
        Conversation next = new Conversation(id, memberId, guestSessionId, locale, channel, ConversationStatus.AI_ACTIVE, lastSeq, version,
            null, null, null, inquiryCategory, inquiryUrgency);
        return new Transition(next, new ConversationEvent(id, ConversationEventKind.HANDOFF_CANCELLED, status, next.status(), actorType,
            actorMemberId, null, null, null, now));
    }

    /**
     * AI_ACTIVE → RESOLVED. 고객(회원) · 비회원이 AI 답변으로 해결됐다고 확인한다(#1783). 담당자와 이관 칸은 비어 있는 채로 둔다.
     * 소유 · 확인한 답변 판정은 Processor 몫이다.
     */
    public Transition confirmResolved(ConversationActorType actorType, Instant now) {
        Objects.requireNonNull(actorType);
        boolean owner = actorType == ConversationActorType.CUSTOMER && memberId != null
            || actorType == ConversationActorType.GUEST && guestSessionId != null;
        if (!owner) {
            throw new IllegalArgumentException("Resolution actor does not own the conversation");
        }
        return changeStatus(ConversationStatus.RESOLVED, actorType, actorType == ConversationActorType.CUSTOMER ? memberId : null, now);
    }

    /** 고객 · 비회원이 확인한 해결인지. 운영자 해결은 HUMAN_ACTIVE 를 거치므로 담당자가 항상 있다. */
    public boolean resolvedByCustomer() {
        return status == ConversationStatus.RESOLVED && assigneeMemberId == null;
    }

    /** WAITING_AGENT → HUMAN_ACTIVE. 담당자는 수락한 어드민 본인이다. */
    public Transition assign(long adminMemberId, Instant now) {
        if (status != ConversationStatus.WAITING_AGENT) {
            throw new ConversationTransitionException(status, ConversationStatus.HUMAN_ACTIVE, ConversationActorType.ADMIN);
        }
        return assignTo(adminMemberId, adminMemberId, now);
    }

    /** 대기 중 또는 상담 중인 대화를 지정한 운영자에게 맡긴다. */
    public Transition assignTo(long actor, long assignee, Instant now) {
        Objects.requireNonNull(now);
        ensureAllowed(ConversationStatus.HUMAN_ACTIVE, ConversationActorType.ADMIN);
        Conversation next = withStatus(ConversationStatus.HUMAN_ACTIVE, assignee);
        return new Transition(next, new ConversationEvent(id, ConversationEventKind.ASSIGNED, status, next.status(), ConversationActorType.ADMIN,
            actor, assignee, null, null, now));
    }

    /** HUMAN_ACTIVE → RESOLVED. */
    public Transition resolve(long adminMemberId, Instant now) {
        return changeStatus(ConversationStatus.RESOLVED, ConversationActorType.ADMIN, adminMemberId, now);
    }

    /** HUMAN_ACTIVE · WAITING_AGENT(스팸 · 중복) → CLOSED. */
    public Transition close(long adminMemberId, Instant now) {
        return changeStatus(ConversationStatus.CLOSED, ConversationActorType.ADMIN, adminMemberId, now);
    }

    /**
     * 열린 상태(AI_ACTIVE · WAITING_AGENT · HUMAN_ACTIVE) · RESOLVED → CLOSED. 시스템 전용이고 담당자 · 이관 칸은 남긴다.
     * 열린 상태를 닫는 호출자는 회원 탈퇴 종료(#1932) 하나다. RESOLVED → CLOSED 는 표에만 두고 호출 경로는 아직 없다.
     */
    public Transition systemClose(Instant now) {
        return changeStatus(ConversationStatus.CLOSED, ConversationActorType.SYSTEM, null, now);
    }

    private Transition changeStatus(ConversationStatus to, ConversationActorType actorType, Long actorMemberId, Instant now) {
        Objects.requireNonNull(now);
        ensureAllowed(to, actorType);
        Conversation next = withStatus(to, assigneeMemberId);
        return new Transition(next, new ConversationEvent(id, ConversationEventKind.STATUS_CHANGED, status, to, actorType, actorMemberId, null,
            null, null, now));
    }

    /** 같은 상태 재요청도 표 밖이라 거절한다. 멱등(200 무변경) 판정은 Processor 몫이다. */
    private void ensureAllowed(ConversationStatus to, ConversationActorType actorType) {
        if (!isAllowed(status, to, actorType)) {
            throw new ConversationTransitionException(status, to, actorType);
        }
    }

    private Conversation withStatus(ConversationStatus to, Long assignee) {
        return new Conversation(id, memberId, guestSessionId, locale, channel, to, lastSeq, version, assignee, handoffReason, handoffRequestedAt,
            inquiryCategory, inquiryUrgency);
    }

    /** 전이 결과: 저장할 새 대화와 같은 트랜잭션에 기록할 이벤트. */
    public record Transition(Conversation conversation, ConversationEvent event) {
        public Transition {
            Objects.requireNonNull(conversation);
            Objects.requireNonNull(event);
        }
    }
}
