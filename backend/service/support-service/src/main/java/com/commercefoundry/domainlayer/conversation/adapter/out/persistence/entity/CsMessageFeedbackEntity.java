package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;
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
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.springframework.data.domain.Persistable;

/**
 * 상담 AI 메시지의 운영자 피드백 — 추가만 한다(#472). 같은 메시지 · 같은 운영자는 한 행이다.
 * 개선 목록은 작성 시각 기간 안에서 {@code created_at DESC, id DESC} 로 읽고 커서도 {@code (created_at, id)} 쌍이라 {@code (created_at, id)} 인덱스를 둔다.
 */
@Entity
@Immutable
@Table(name = "support_cs_message_feedback", comment = "상담 AI 메시지의 운영자 피드백 (추가만 한다)",
    uniqueConstraints = @UniqueConstraint(name = "uk_support_cs_message_feedback_message_id_reviewer_member_id", columnNames = {"message_id", "reviewer_member_id"}),
    indexes = @Index(name = "idx_support_cs_message_feedback_created_at_id", columnList = "created_at, id"),
    check = @CheckConstraint(name = "ck_support_cs_message_feedback_state", constraint = "id > 0 and conversation_id > 0 and message_id > 0 "
        + "and reviewer_member_id > 0 and (masked_memo is null or length(trim(masked_memo)) > 0)"))
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class CsMessageFeedbackEntity extends BaseEntity implements Persistable<Long> {

    @Id
    @Column(comment = "피드백 아이디 (Snowflake)")
    private Long id;

    @Column(nullable = false, comment = "대화 아이디 (FK: support_conversation.id)")
    private long conversationId;

    @Column(nullable = false, comment = "피드백 대상 AI 메시지 아이디 (FK: support_message.id)")
    private long messageId;

    @Column(nullable = false, comment = "피드백 작성 운영자 아이디 (외부 FK: auth-service member.id)")
    private long reviewerMemberId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24, comment = "운영자 피드백 사유")
    private CsMessageFeedbackReason reason;

    @Column(length = 500, comment = "저장 전에 마스킹한 선택 메모")
    private String maskedMemo;

    @Override
    public boolean isNew() {
        return getCreatedAt() == null;
    }
}
