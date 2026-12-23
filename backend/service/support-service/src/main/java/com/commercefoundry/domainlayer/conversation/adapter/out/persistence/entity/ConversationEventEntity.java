package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReason;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReasonDetail;
import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Persistable;

/**
 * 상담 대화 상태 전이 기록 — 추가만 한다. 전이와 같은 트랜잭션에 쓴다(#471). 도메인 {@code ConversationEvent} 와 같은 규칙을 DB 에도 둔다.
 */
@Entity
@Table(name = "support_conversation_event", comment = "상담 대화 상태 전이 기록 (추가만 한다)",
    indexes = @Index(name = "idx_support_conversation_event_conversation_id_id", columnList = "conversation_id, id"),
    check = {@CheckConstraint(name = "ck_support_conversation_event_state", constraint = "id > 0 and conversation_id > 0 and "
        + "(from_status <> to_status or (kind = 'ASSIGNED' and actor_type = 'ADMIN' and from_status = 'HUMAN_ACTIVE' and to_status = 'HUMAN_ACTIVE')) and "
        + "((actor_type in ('CUSTOMER', 'ADMIN') and actor_member_id is not null and actor_member_id > 0) or "
        + "(actor_type in ('GUEST', 'SYSTEM') and actor_member_id is null)) and "
        + "((kind = 'HANDOFF_REQUESTED' and reason is not null) or (kind <> 'HANDOFF_REQUESTED' and reason is null)) and "
        + "((kind = 'ASSIGNED' and assignee_member_id is not null and assignee_member_id > 0) or (kind <> 'ASSIGNED' and assignee_member_id is null))"),
        @CheckConstraint(name = "ck_support_conversation_event_reason_detail",
            constraint = "reason_detail is null or (kind = 'HANDOFF_REQUESTED' and reason = 'AI_DECISION')")})
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ConversationEventEntity extends BaseEntity implements Persistable<Long> {
    @Id
    @Column(comment = "기록 아이디 (Snowflake)")
    private Long id;

    @Column(nullable = false, comment = "대화 아이디 (FK: support_conversation.id)")
    private Long conversationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30, comment = "전이 종류")
    private ConversationEventKind kind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, comment = "이전 상태")
    private ConversationStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, comment = "바뀐 상태")
    private ConversationStatus toStatus;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, comment = "바꾼 주체 유형")
    private ConversationActorType actorType;

    @Column(comment = "바꾼 회원 · 운영자 아이디 (외부 FK: auth-service member.id), 비회원 · 시스템이면 null")
    private Long actorMemberId;

    @Column(comment = "수락으로 정해진 담당 상담원 아이디 (외부 FK: auth-service member.id), 수락 기록에만 있다")
    private Long assigneeMemberId;

    @Enumerated(EnumType.STRING)
    @Column(length = 20, comment = "상담원 이관 진입 경로, 이관 요청 기록에만 있다")
    private HandoffReason reason;

    @Enumerated(EnumType.STRING)
    @Column(length = 30, comment = "AI 판단 이관의 세부 사유, AI_DECISION 이관 기록에만 있다 (세부 사유 저장 전 기록은 null)")
    private HandoffReasonDetail reasonDetail;

    @Column(nullable = false, comment = "전이 시각 (UTC)")
    private Instant occurredAt;

    @Override
    public boolean isNew() {
        return getCreatedAt() == null;
    }
}
