package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedback.Reason;
import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.springframework.data.domain.Persistable;

@Entity
@Immutable
@Table(name = "support_cs_message_feedback", comment = "상담 AI 메시지의 운영자 피드백 (추가만 한다)",
    uniqueConstraints = @UniqueConstraint(name = "uk_support_cs_message_feedback_message_id_reviewer_member_id", columnNames = {"message_id", "reviewer_member_id"}),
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

    @Column(nullable = false, comment = "대화 아이디 (support_conversation.id 참조값)")
    private long conversationId;

    @Column(nullable = false, comment = "피드백 대상 AI 메시지 아이디 (support_message.id 참조값)")
    private long messageId;

    @Column(nullable = false, comment = "피드백 작성 운영자 아이디 (auth-service member.id 참조값)")
    private long reviewerMemberId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24, comment = "운영자 피드백 사유")
    private Reason reason;

    @Column(length = 500, comment = "저장 전에 마스킹한 선택 메모")
    private String maskedMemo;

    @Override
    public boolean isNew() {
        return getCreatedAt() == null;
    }
}
