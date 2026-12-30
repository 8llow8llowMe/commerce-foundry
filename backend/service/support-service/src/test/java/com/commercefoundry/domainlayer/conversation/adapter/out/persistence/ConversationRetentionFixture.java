package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.AI_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.CLOSED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.HUMAN_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.RESOLVED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.WAITING_AGENT;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReason;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** 상담 본문 보존 정리(#470) 시험의 합성 대화. 원시 SQL 로 넣어 과거 시각 · 끊긴 기록도 만든다. */
final class ConversationRetentionFixture {

    static final String ROUTINE = "배송 언제 오나요?";
    static final Instant STORED_AT = Instant.parse("2020-01-01T00:00:00.123456Z");
    private static final long AGENT = 99L;

    private final JdbcTemplate jdbc;
    private long sequence = 1_000_000;

    ConversationRetentionFixture(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void clear() {
        jdbc.update("delete from support.support_conversation_retention_hold");
        jdbc.update("delete from support.support_message");
        jdbc.update("delete from support.support_conversation_event");
        jdbc.update("delete from support.support_conversation");
    }

    /** 회원의 종료된 한국어 배송 문의. 소유자 아이디는 대화 아이디와 같다. */
    Conversation member(long id) {
        return new Conversation(id, true);
    }

    Conversation guest(long id) {
        return new Conversation(id, false);
    }

    /** 걸려 있는 보류. */
    void hold(long conversationId) {
        Timestamp storedAt = Timestamp.from(STORED_AT);
        jdbc.update("""
            insert into support.support_conversation_retention_hold
                (id, conversation_id, active_conversation_id, reason, placed_by_member_id, placed_at, version, created_at, updated_at)
            values (?, ?, ?, 'CUSTOMER_DISPUTE', ?, ?, 0, ?, ?)
            """, ++sequence, conversationId, conversationId, AGENT, storedAt, storedAt, storedAt);
    }

    void releaseHold(long conversationId) {
        jdbc.update("""
            update support.support_conversation_retention_hold
            set active_conversation_id = null, release_reason = 'REASON_ENDED', released_by_member_id = placed_by_member_id, released_at = placed_at
            where active_conversation_id = ?
            """, conversationId);
    }

    List<String> contents(long conversationId) {
        return jdbc.queryForList("select content from support.support_message where conversation_id = ? order by seq", String.class, conversationId);
    }

    /** 정리가 바꿔도 되는 두 칸을 뺀 메시지 전부. */
    List<Map<String, Object>> untouchedMessageColumns() {
        List<Map<String, Object>> rows = jdbc.queryForList("select * from support.support_message order by id");
        rows.forEach(row -> row.keySet().removeAll(List.of("content", "updated_at")));
        return rows;
    }

    List<Map<String, Object>> rows(String table) {
        return jdbc.queryForList("select * from support." + table + " order by id");
    }

    void statusChanged(long conversationId, ConversationStatus from, ConversationStatus to, Instant occurredAt) {
        event(conversationId, "STATUS_CHANGED", from, to, null, null, occurredAt);
    }

    private void event(long conversationId, String kind, ConversationStatus from, ConversationStatus to, HandoffReason reason, Long assignee, Instant occurredAt) {
        Timestamp storedAt = Timestamp.from(occurredAt);
        boolean admin = assignee != null;
        jdbc.update("""
            insert into support.support_conversation_event
                (id, conversation_id, kind, from_status, to_status, actor_type, actor_member_id, assignee_member_id, reason, occurred_at, created_at, updated_at)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, ++sequence, conversationId, kind, from.name(), to.name(), admin ? "ADMIN" : "SYSTEM", assignee, assignee,
            reason == null ? null : reason.name(), storedAt, storedAt, storedAt);
    }

    final class Conversation {
        private final long id;
        private final boolean member;
        private InquiryCategory category = InquiryCategory.DELIVERY;
        private InquiryUrgency urgency = InquiryUrgency.NORMAL;
        private ConversationLocale locale = ConversationLocale.KO;
        private ConversationStatus status = CLOSED;
        private Long assignee;
        private HandoffReason handoffReason;
        private long lastSeq;

        private Conversation(long id, boolean member) {
            this.id = id;
            this.member = member;
        }

        Conversation inquiry(InquiryCategory category, InquiryUrgency urgency) {
            this.category = category;
            this.urgency = urgency;
            return this;
        }

        Conversation english() {
            locale = ConversationLocale.EN;
            return this;
        }

        Conversation status(ConversationStatus status) {
            this.status = status;
            return this;
        }

        Conversation assignee() {
            assignee = AGENT;
            return this;
        }

        Conversation handoffReason() {
            handoffReason = HandoffReason.CUSTOMER_REQUEST;
            return this;
        }

        Conversation customer(String content) {
            return message("CUSTOMER", content, null, null);
        }

        Conversation agent(String content) {
            return message("AGENT", content, null, null);
        }

        /** 바로 앞 메시지에 답한 게시 FAQ 답변. */
        Conversation ai(String content) {
            return message("AI", content, 700L, 2);
        }

        Conversation resolvedAt(Instant occurredAt) {
            statusChanged(id, AI_ACTIVE, RESOLVED, occurredAt);
            return this;
        }

        Conversation closedAt(Instant occurredAt) {
            statusChanged(id, AI_ACTIVE, CLOSED, occurredAt);
            return this;
        }

        Conversation closedAfterResolvedAt(Instant occurredAt) {
            statusChanged(id, RESOLVED, CLOSED, occurredAt);
            return this;
        }

        Conversation cancelledHandoff(Instant occurredAt) {
            event(id, "HANDOFF_REQUESTED", AI_ACTIVE, WAITING_AGENT, HandoffReason.CUSTOMER_REQUEST, null, occurredAt);
            event(id, "HANDOFF_CANCELLED", WAITING_AGENT, AI_ACTIVE, null, null, occurredAt);
            return this;
        }

        Conversation assigned(Instant occurredAt) {
            event(id, "ASSIGNED", WAITING_AGENT, HUMAN_ACTIVE, null, AGENT, occurredAt);
            return this;
        }

        /** 대화 행은 마지막에 넣는다 — 순번이 메시지 수와 맞는다. */
        void insert() {
            Timestamp storedAt = Timestamp.from(STORED_AT);
            jdbc.update("""
                insert into support.support_conversation
                    (id, created_at, updated_at, channel, last_seq, locale, member_id, guest_session_id, open_member_id, open_guest_session_id, status,
                     inquiry_category, inquiry_urgency, assignee_member_id, handoff_reason, handoff_requested_at, version)
                values (?, ?, ?, 'WEB', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 7)
                """, id, storedAt, storedAt, lastSeq, locale.name(), member ? id : null, member ? null : id, member && status.isOpen() ? id : null,
                !member && status.isOpen() ? id : null, status.name(), category == null ? null : category.name(), urgency == null ? null : urgency.name(),
                assignee, handoffReason == null ? null : handoffReason.name(), handoffReason == null ? null : storedAt);
        }

        private Conversation message(String authorType, String content, Long documentId, Integer revisionNumber) {
            boolean ai = authorType.equals("AI");
            boolean agent = authorType.equals("AGENT");
            Timestamp storedAt = Timestamp.from(STORED_AT);
            long previousId = sequence;
            jdbc.update("""
                insert into support.support_message
                    (id, conversation_id, seq, author_type, author_member_id, author_guest_session_id, client_message_id, source_customer_message_id,
                     knowledge_document_id, knowledge_revision_number, status, content, created_at, updated_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'COMPLETED', ?, ?, ?)
                """, ++sequence, id, ++lastSeq, authorType, agent ? Long.valueOf(AGENT) : ai || !member ? null : Long.valueOf(id),
                ai || agent || member ? null : Long.valueOf(id), ai ? null : UUID.randomUUID().toString(), ai ? Long.valueOf(previousId) : null,
                documentId, revisionNumber, content, storedAt, storedAt);
            return this;
        }
    }
}
