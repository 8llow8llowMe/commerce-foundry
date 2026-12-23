package com.commercefoundry.domainlayer.conversation.application.info;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReason;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReasonDetail;
import java.time.Instant;
import java.util.List;

/** 어드민 상담 상세: 요약 + 상태 전이 기록(오래된 순) + 같은 고객의 직전 대화 요약(없으면 null, #1783). */
public record ConversationAdminDetailInfo(ConversationAdminSummaryInfo conversation, List<Event> events,
                                          ConversationAdminSummaryInfo previousConversation) {
    public ConversationAdminDetailInfo {
        events = List.copyOf(events);
    }

    public record Event(ConversationEventKind kind, ConversationStatus fromStatus, ConversationStatus toStatus, ConversationActorType actorType,
                        Long actorMemberId, Long assigneeMemberId, HandoffReason reason, HandoffReasonDetail reasonDetail, Instant occurredAt) {
        public static Event from(ConversationEvent event) {
            return new Event(event.kind(), event.fromStatus(), event.toStatus(), event.actorType(), event.actorMemberId(), event.assigneeMemberId(),
                event.reason(), event.reasonDetail(), event.occurredAt());
        }
    }
}
