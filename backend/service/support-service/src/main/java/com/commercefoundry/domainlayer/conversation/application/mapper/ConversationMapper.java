package com.commercefoundry.domainlayer.conversation.application.mapper;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEventEntity;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEvent;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ConversationMapper {
    default ConversationEntity toEntity(Conversation value) {
        return ConversationEntity.builder().id(value.id()).memberId(value.memberId()).guestSessionId(value.guestSessionId()).locale(value.locale())
            .channel(value.channel()).status(value.status()).lastSeq(value.lastSeq()).version(value.version())
            .assigneeMemberId(value.assigneeMemberId()).handoffReason(value.handoffReason()).handoffRequestedAt(value.handoffRequestedAt())
            .inquiryCategory(value.inquiryCategory()).inquiryUrgency(value.inquiryUrgency())
            // 열린 소유자 칸(#470 B2b-2) — 엔티티 저장 직전 콜백도 같은 값으로 맞춘다
            .openMemberId(value.status().isOpen() ? value.memberId() : null)
            .openGuestSessionId(value.status().isOpen() ? value.guestSessionId() : null).build();
    }

    default Conversation toDomain(ConversationEntity value) {
        return new Conversation(value.getId(), value.getMemberId(), value.getGuestSessionId(), value.getLocale(), value.getChannel(), value.getStatus(),
            value.getLastSeq(), value.getVersion(), value.getAssigneeMemberId(), value.getHandoffReason(), value.getHandoffRequestedAt(),
            value.getInquiryCategory(), value.getInquiryUrgency());
    }

    default ConversationEventEntity toEventEntity(long id, ConversationEvent value) {
        return ConversationEventEntity.builder().id(id).conversationId(value.conversationId()).kind(value.kind()).fromStatus(value.fromStatus())
            .toStatus(value.toStatus()).actorType(value.actorType()).actorMemberId(value.actorMemberId()).assigneeMemberId(value.assigneeMemberId())
            .reason(value.reason()).reasonDetail(value.reasonDetail()).occurredAt(value.occurredAt()).build();
    }

    default ConversationEvent toEventDomain(ConversationEventEntity value) {
        return new ConversationEvent(value.getConversationId(), value.getKind(), value.getFromStatus(), value.getToStatus(), value.getActorType(),
            value.getActorMemberId(), value.getAssigneeMemberId(), value.getReason(), value.getReasonDetail(), value.getOccurredAt());
    }
}
