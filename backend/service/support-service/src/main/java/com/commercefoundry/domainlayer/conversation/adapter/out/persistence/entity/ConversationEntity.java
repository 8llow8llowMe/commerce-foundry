package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationChannel;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReason;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency;
import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "support_conversation", comment = "고객 상담 대화",
    indexes = {
        // 상담원 대기 큐(#471 A2): 상태별 이관 요청 오래된 순
        @Index(name = "idx_support_conversation_status_handoff_requested_at_id", columnList = "status, handoff_requested_at, id"),
        // 어드민 상세의 직전 대화(#1783): 같은 회원 · 비회원 세션의 아이디 내림차순 1건
        @Index(name = "idx_support_conversation_member_id_id", columnList = "member_id, id"),
        @Index(name = "idx_support_conversation_guest_session_id_id", columnList = "guest_session_id, id")
    },
    check = {
        @CheckConstraint(name = "ck_support_conversation_state", constraint = "id > 0 and last_seq >= 0 and "
            + "((member_id is not null and member_id > 0 and guest_session_id is null) or "
            + "(member_id is null and guest_session_id is not null and guest_session_id > 0))"),
        // 이관 칸은 state check 와 따로 둔다 — #470 B2b-2 가 state check 를 바꿔도 부딪히지 않게
        @CheckConstraint(name = "ck_support_conversation_handoff", constraint = "(assignee_member_id is null or assignee_member_id > 0) and "
            + "((handoff_reason is null and handoff_requested_at is null) or (handoff_reason is not null and handoff_requested_at is not null))"),
        // 문의 분류(#222) — 분류와 긴급도는 함께 있거나 함께 없다
        @CheckConstraint(name = "ck_support_conversation_inquiry", constraint = "(inquiry_category is null and inquiry_urgency is null) or "
            + "(inquiry_category is not null and inquiry_urgency is not null)"),
        // 열린 소유자 칸(#470 B2b-2) — 열린 대화면 소유자 칸을 그대로 옮기고, 해결 · 종료면 둘 다 비운다. 두 유니크가 "소유자당 열린 대화 1개" 를 막는다
        @CheckConstraint(name = "ck_support_conversation_open", constraint = "(status in ('RESOLVED','CLOSED') and open_member_id is null "
            + "and open_guest_session_id is null) or (status not in ('RESOLVED','CLOSED') and ((member_id is not null and open_member_id = member_id "
            + "and open_guest_session_id is null) or (guest_session_id is not null and open_guest_session_id = guest_session_id "
            + "and open_member_id is null)))")
    },
    uniqueConstraints = {
        @UniqueConstraint(name = "uk_support_conversation_open_member_id", columnNames = "open_member_id"),
        @UniqueConstraint(name = "uk_support_conversation_open_guest_session_id", columnNames = "open_guest_session_id")
    })
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ConversationEntity extends BaseEntity {
    @Id
    @Column(comment = "대화 아이디 (Snowflake)")
    private Long id;

    @Column(comment = "회원 아이디 (외부 FK: auth-service member.id)")
    private Long memberId;

    @Column(comment = "비회원 세션 아이디 (FK: support_guest_session.id)")
    private Long guestSessionId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 2, comment = "상담 언어")
    private ConversationLocale locale;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, comment = "상담 채널")
    private ConversationChannel channel;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, comment = "상담 상태")
    private ConversationStatus status;

    @Column(nullable = false, comment = "마지막 메시지 순번, 신규 대화는 0")
    private long lastSeq;

    @Column(comment = "담당 상담원 아이디 (외부 FK: auth-service member.id), 수락 전 null")
    private Long assigneeMemberId;

    @Enumerated(EnumType.STRING)
    @Column(length = 20, comment = "상담원 이관 진입 경로, 이관 전 · 취소 후 null")
    private HandoffReason handoffReason;

    @Column(comment = "상담원 이관 요청 시각 (UTC), 이관 사유와 함께 채운다")
    private Instant handoffRequestedAt;

    @Enumerated(EnumType.STRING)
    @Column(length = 20, comment = "고객 메시지의 문의 분류, 고객 메시지가 없거나 분류를 남기기 전 대화는 null")
    private InquiryCategory inquiryCategory;

    @Enumerated(EnumType.STRING)
    @Column(length = 20, comment = "대화의 가장 높은 문의 긴급도, 문의 분류와 함께 채운다")
    private InquiryUrgency inquiryUrgency;

    @Column(comment = "열린 대화의 회원 아이디 — 해결 · 종료면 null (회원당 열린 대화 1개 유니크)")
    private Long openMemberId;

    @Column(comment = "열린 대화의 비회원 세션 아이디 — 해결 · 종료면 null (세션당 열린 대화 1개 유니크)")
    private Long openGuestSessionId;

    @Version
    @Column(nullable = false, comment = "낙관적 락 버전")
    private Long version;

    /** 열린 소유자 칸은 상태와 소유자에서만 나온다 — 저장 경로 어디서 만들든 같은 값을 쓴다. */
    @PrePersist
    @PreUpdate
    void syncOpenOwner() {
        boolean open = status != null && status.isOpen();
        openMemberId = open ? memberId : null;
        openGuestSessionId = open ? guestSessionId : null;
    }
}
