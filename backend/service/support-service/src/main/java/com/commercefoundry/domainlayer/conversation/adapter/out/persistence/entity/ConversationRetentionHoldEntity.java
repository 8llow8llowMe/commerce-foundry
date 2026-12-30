package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReason;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReleaseReason;
import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 상담 본문 보존 정리에서 대화를 빼는 보류(#470). 한 행이 보류 한 번이고 지우지 않는다 — 풀면 해제 칸을 한 번만 채운다.
 * {@code support_conversation} 에 칸을 더하지 않아 이 표가 없어도 상담 기능은 그대로고, 정리는 질의가 실패해 아무것도 지우지 않는다.
 */
@Entity
@Table(name = "support_conversation_retention_hold", comment = "상담 본문 보존 정리 보류 (한 행이 보류 한 번)",
    uniqueConstraints = @UniqueConstraint(name = "uk_support_conversation_retention_hold_active_conversation_id", columnNames = "active_conversation_id"),
    indexes = @Index(name = "idx_support_conversation_retention_hold_conversation_id_id", columnList = "conversation_id, id"),
    check = @CheckConstraint(name = "ck_support_conversation_retention_hold_state", constraint = "id > 0 and conversation_id > 0 and placed_by_member_id > 0 "
        + "and ((active_conversation_id is not null and active_conversation_id = conversation_id and release_reason is null "
        + "and released_by_member_id is null and released_at is null) or (active_conversation_id is null and release_reason is not null "
        + "and released_by_member_id is not null and released_by_member_id > 0 and released_at is not null and released_at >= placed_at))"))
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ConversationRetentionHoldEntity extends BaseEntity {
    @Id
    @Column(comment = "보류 아이디 (Snowflake)")
    private Long id;

    @Column(nullable = false, updatable = false, comment = "대화 아이디 (FK: support_conversation.id)")
    private long conversationId;

    @Column(comment = "걸려 있는 보류의 대화 아이디 — 풀면 null (대화당 걸린 보류 1개 유니크)")
    private Long activeConversationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 32, comment = "보류 사유")
    private ConversationRetentionHoldReason reason;

    @Column(nullable = false, updatable = false, comment = "보류한 운영자 아이디 (외부 FK: auth-service member.id)")
    private long placedByMemberId;

    @Column(nullable = false, updatable = false, comment = "보류한 시각 (UTC)")
    private Instant placedAt;

    @Enumerated(EnumType.STRING)
    @Column(length = 32, comment = "해제 사유, 걸려 있으면 null")
    private ConversationRetentionHoldReleaseReason releaseReason;

    @Column(comment = "해제한 운영자 아이디 (외부 FK: auth-service member.id), 걸려 있으면 null")
    private Long releasedByMemberId;

    @Column(comment = "해제한 시각 (UTC), 걸려 있으면 null")
    private Instant releasedAt;

    @Version
    @Column(nullable = false, comment = "낙관적 락 버전")
    private Long version;
}
