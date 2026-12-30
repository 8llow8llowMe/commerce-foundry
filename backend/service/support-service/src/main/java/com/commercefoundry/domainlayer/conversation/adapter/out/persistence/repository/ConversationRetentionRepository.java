package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEntity;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.Repository;

/** 상담 본문 보존 정리(#470). 저장된 메시지 본문을 바꾸는 UPDATE 는 여기만 연다. 빈 목록은 어댑터가 넘기지 않는다. */
public interface ConversationRetentionRepository extends Repository<ConversationEntity, Long> {

    /** Hibernate 가 {@code for ... skip locked} 로 바꾸는 잠금 대기 값. */
    String SKIP_LOCKED = "-2";

    /**
     * 만료 후보. 마지막 종료 시각이 구분별 경계보다 앞인 종료 대화다(종료 기록이 없으면 비교가 null 이라 빠진다). 여기의 조건은 후보를 좁히는 용도이고
     * 구분의 최종 판정은 잠근 뒤 {@code ConversationRetentionSubject} 가 한다 — 취소한 이관과 본문은 거기서 3년으로 걸러진다.
     *
     * <p>종료 시각은 대화마다 {@code max} 로 읽는다. 경계마다 {@code not exists} 를 두면 PostgreSQL 이 묶음마다 전이 기록 전체를 훑고,
     * 메시지에 커서 조건이 없으면 앞 대화의 메시지를 처음부터 다시 훑는다. {@code cast} 가 없으면 PostgreSQL 이 {@code case} 안의 파라미터를 문자로 본다.
     *
     * <p>보류가 걸린 대화는 후보가 아니다. 이 조회 뒤에 걸린 보류는 {@link #findHeldIds} 로 다시 본다.
     */
    @Query("""
        select c.id from ConversationEntity c
        where c.id > :afterId and c.status in (RESOLVED, CLOSED)
          and not exists (select 1 from ConversationRetentionHoldEntity h where h.activeConversationId = c.id)
          and (select max(e.occurredAt) from ConversationEventEntity e
              where e.conversationId = c.id and e.kind = STATUS_CHANGED and e.toStatus in (RESOLVED, CLOSED))
            < case when c.inquiryCategory in (DELIVERY, SIZE) and c.inquiryUrgency = NORMAL and c.assigneeMemberId is null and c.handoffReason is null
                then case when c.memberId is not null then cast(:memberCutoff as Instant) else cast(:guestCutoff as Instant) end
                else cast(:disputeCutoff as Instant) end
          and exists (select 1 from MessageEntity m where m.conversationId = c.id and m.conversationId > :afterId and m.content not in :erasedContents)
        order by c.id asc
        """)
    List<Long> findCandidateIds(long afterId, Instant disputeCutoff, Instant memberCutoff, Instant guestCutoff, Collection<String> erasedContents, Limit limit);

    @Query("select c from ConversationEntity c where c.id in :ids order by c.id asc")
    List<ConversationEntity> findByIds(Collection<Long> ids);

    /**
     * 모든 상태 전이가 이 행을 UPDATE 하므로 행 잠금으로 전이와 순서가 정해진다. 상담을 기다리게 하지 않도록 잠긴 행은 건너뛴다.
     * 상태 조건은 두지 않는다 — 그 사이 다시 열린 대화가 "잠겨 있던 대화" 로 잘못 세인다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = SKIP_LOCKED))
    @Query("select c from ConversationEntity c where c.id in :ids order by c.id asc")
    List<ConversationEntity> tryLockByIds(Collection<Long> ids);

    @Query("""
        select e.conversationId as conversationId, max(e.occurredAt) as lastEndedAt from ConversationEventEntity e
        where e.conversationId in :ids and e.kind = STATUS_CHANGED and e.toStatus in (RESOLVED, CLOSED)
        group by e.conversationId
        """)
    List<LastEndedRow> findLastEndedAt(Collection<Long> ids);

    @Query("select distinct e.conversationId from ConversationEventEntity e where e.conversationId in :ids and e.kind in (HANDOFF_REQUESTED, ASSIGNED)")
    List<Long> findHandedOffIds(Collection<Long> ids);

    @Query("select h.activeConversationId from ConversationRetentionHoldEntity h where h.activeConversationId in :ids")
    List<Long> findHeldIds(Collection<Long> ids);

    @Query("""
        select m.conversationId as conversationId, sum(case when m.content not in :erasedContents then 1 else 0 end) as remainingMessages,
            sum(case when m.authorType = AGENT then 1 else 0 end) as agentMessages
        from MessageEntity m where m.conversationId in :ids group by m.conversationId
        """)
    List<MessageCountRow> countMessages(Collection<Long> ids, Collection<String> erasedContents);

    @Query("select m.conversationId as conversationId, m.content as content from MessageEntity m where m.conversationId in :ids and m.authorType = CUSTOMER")
    List<CustomerContentRow> findCustomerContents(Collection<Long> ids);

    /**
     * 본문과 수정 시각만 바꾼다. 종료 상태 · 보류 조건은 잠금 재확인과 겹치지만, 되돌릴 수 없는 문장이라 문장 자신도 열린 대화와 보류한 대화를 거른다.
     * 겹친 보류와의 순서는 이 조건이 아니라 대화 행 잠금이 정한다 — 문장이 시작된 뒤 커밋된 보류는 여기서 보이지 않는다.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
        update MessageEntity m set m.content = :erasedContent, m.updatedAt = :erasedAt
        where m.conversationId in :ids and m.content not in :erasedContents
          and exists (select 1 from ConversationEntity c where c.id = m.conversationId and c.status in (RESOLVED, CLOSED))
          and not exists (select 1 from ConversationRetentionHoldEntity h where h.activeConversationId = m.conversationId)
        """)
    int eraseContents(Collection<Long> ids, String erasedContent, Collection<String> erasedContents, Instant erasedAt);

    @Query("""
        select count(c) from ConversationEntity c
        where c.status in (RESOLVED, CLOSED)
          and not exists (select 1 from ConversationEventEntity e
              where e.conversationId = c.id and e.kind = STATUS_CHANGED and e.toStatus in (RESOLVED, CLOSED))
          and exists (select 1 from MessageEntity m where m.conversationId = c.id and m.content not in :erasedContents)
        """)
    long countUndated(Collection<String> erasedContents);

    interface LastEndedRow {
        Long getConversationId();

        Instant getLastEndedAt();
    }

    interface MessageCountRow {
        Long getConversationId();

        long getRemainingMessages();

        long getAgentMessages();
    }

    interface CustomerContentRow {
        Long getConversationId();

        String getContent();
    }
}
