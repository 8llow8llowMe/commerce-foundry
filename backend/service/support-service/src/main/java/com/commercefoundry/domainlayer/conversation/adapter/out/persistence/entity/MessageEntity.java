package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageStatus;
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
import org.hibernate.annotations.ColumnDefault;
import org.springframework.data.domain.Persistable;

/**
 * {@code @Immutable} 을 두지 않는다 — Hibernate 7 은 그 엔티티의 bulk UPDATE 를 거절해 보존 기간이 지난 본문 정리(#470, {@code ConversationRetentionRepository})가 막힌다.
 * 대신 모든 칸을 {@code updatable = false} 로 둬 dirty check · merge 로는 저장된 메시지가 바뀌지 않게 한다.
 */
@Entity
@Table(name = "support_message", comment = "고객 상담 메시지", uniqueConstraints = {
    @UniqueConstraint(name = "uk_support_message_conversation_id_seq", columnNames = {"conversation_id", "seq"}),
    @UniqueConstraint(name = "uk_support_message_conversation_id_client_message_id", columnNames = {"conversation_id", "client_message_id"}),
    @UniqueConstraint(name = "uk_support_message_conversation_id_source_customer_message_id", columnNames = {"conversation_id", "source_customer_message_id"})
}, check = {
    @CheckConstraint(name = "ck_support_message_state", constraint = "id > 0 and conversation_id > 0 and seq > 0 and length(trim(content)) > 0 and "
        + "((author_type = 'AI' and author_member_id is null and author_guest_session_id is null and client_message_id is null "
        + "and source_customer_message_id is not null and source_customer_message_id > 0) or "
        + "(author_type in ('CUSTOMER', 'AGENT') and client_message_id is not null and source_customer_message_id is null and "
        + "((author_member_id is not null and author_member_id > 0 and author_guest_session_id is null) or "
        + "(author_member_id is null and author_guest_session_id is not null and author_guest_session_id > 0))))"),
    // 상담원 메시지(#471 A3)의 작성자는 상담원 회원 아이디다 — 비회원 세션으로 쓸 수 없다
    @CheckConstraint(name = "ck_support_message_agent_author", constraint = "author_type <> 'AGENT' or author_member_id is not null"),
    @CheckConstraint(name = "ck_support_message_faq_evidence", constraint = "(knowledge_document_id is null and knowledge_revision_number is null) or "
        + "(author_type = 'AI' and knowledge_document_id is not null and knowledge_document_id > 0 "
        + "and knowledge_revision_number is not null and knowledge_revision_number > 0)"),
    @CheckConstraint(name = "ck_support_message_shipment_answer", constraint = "shipment_answer = false or "
        + "(author_type = 'AI' and knowledge_document_id is null and knowledge_revision_number is null)"),
    @CheckConstraint(name = "ck_support_message_catalog_evidence", constraint = "(catalog_source_id is null and catalog_evidence_hash is null) or "
        + "(author_type = 'AI' and knowledge_document_id is null and knowledge_revision_number is null and shipment_answer = false "
        + "and catalog_source_id is not null and catalog_evidence_hash is not null and length(catalog_evidence_hash) = 64)")
})
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class MessageEntity extends BaseEntity implements Persistable<Long> {
    @Id
    @Column(updatable = false, comment = "메시지 아이디 (Snowflake)")
    private Long id;

    @Column(updatable = false, nullable = false, comment = "대화 아이디 (FK: support_conversation.id)")
    private long conversationId;

    @Column(updatable = false, nullable = false, comment = "대화별 단조 증가 순번")
    private long seq;

    @Enumerated(EnumType.STRING)
    @Column(updatable = false, nullable = false, length = 20, comment = "원 작성자 유형")
    private MessageAuthorType authorType;

    @Column(updatable = false, comment = "원 작성 회원 아이디 (외부 FK: auth-service member.id)")
    private Long authorMemberId;

    @Column(updatable = false, comment = "원 작성 비회원 세션 아이디 (FK: support_guest_session.id)")
    private Long authorGuestSessionId;

    @Enumerated(EnumType.STRING)
    @Column(updatable = false, nullable = false, length = 20, comment = "메시지 완료 상태")
    private MessageStatus status;

    @Column(updatable = false, length = 36, comment = "대화별 멱등 요청 키 (canonical lowercase UUID)")
    private String clientMessageId;

    @Column(updatable = false, comment = "AI 답변을 생성한 같은 대화의 고객 메시지 아이디")
    private Long sourceCustomerMessageId;

    @Column(updatable = false, comment = "FAQ 답변 근거 문서 아이디 (knowledge_document.id 참조값)")
    private Long knowledgeDocumentId;

    @Column(updatable = false, comment = "FAQ 답변 근거 문서 리비전 번호")
    private Integer knowledgeRevisionNumber;

    @ColumnDefault("false")
    @Column(updatable = false, nullable = false, comment = "회원 대화에 공개하는 배송 상태 자동 답변 여부")
    private boolean shipmentAnswer;

    @Column(updatable = false, length = 64, comment = "공개 상품 답변의 출처 (public-product:<id> · public-size-chart:<id>, 외부 참조: product-service product.id)")
    private String catalogSourceId;

    @Column(updatable = false, length = 64, comment = "공개 상품 답변을 만든 근거 JSON 의 SHA-256 (소문자 hex)")
    private String catalogEvidenceHash;

    @Column(updatable = false, nullable = false, length = 2000, comment = "NFKC 정규화 및 개인정보 마스킹된 본문")
    private String content;

    @Override
    public boolean isNew() {
        return getCreatedAt() == null;
    }
}
