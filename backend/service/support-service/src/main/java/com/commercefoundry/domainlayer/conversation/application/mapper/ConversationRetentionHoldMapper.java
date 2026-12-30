package com.commercefoundry.domainlayer.conversation.application.mapper;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationRetentionHoldEntity;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHold;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHold.Release;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ConversationRetentionHoldMapper {
    default ConversationRetentionHoldEntity toEntity(ConversationRetentionHold value) {
        Release release = value.release();
        return ConversationRetentionHoldEntity.builder().id(value.id()).conversationId(value.conversationId()).reason(value.reason())
            .placedByMemberId(value.placedByMemberId()).placedAt(value.placedAt()).releaseReason(release == null ? null : release.reason())
            .releasedByMemberId(release == null ? null : release.releasedByMemberId()).releasedAt(release == null ? null : release.releasedAt())
            // 정리가 보는 칸이다. 해제 기록과 어긋난 값은 DB 제약이 막는다
            .activeConversationId(value.active() ? value.conversationId() : null).version(value.version()).build();
    }

    default ConversationRetentionHold toDomain(ConversationRetentionHoldEntity value) {
        Release release = value.getReleasedAt() == null ? null : new Release(value.getReleaseReason(), value.getReleasedByMemberId(), value.getReleasedAt());
        return new ConversationRetentionHold(value.getId(), value.getConversationId(), value.getReason(), value.getPlacedByMemberId(), value.getPlacedAt(),
            release, value.getVersion());
    }
}
