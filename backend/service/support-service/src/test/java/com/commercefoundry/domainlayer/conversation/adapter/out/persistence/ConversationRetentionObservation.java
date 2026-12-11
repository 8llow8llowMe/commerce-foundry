package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.CLOSED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.RESOLVED;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 합성 시험이 쓰는 읽기 전용 후보 집계. */
record ConversationRetentionObservation(int conversationCount, long messageCount, boolean hasMore) {
    private static final List<ConversationStatus> TERMINAL_STATUSES = List.of(RESOLVED, CLOSED);

    static ConversationRetentionObservation observe(
        EntityManager entityManager, PlatformTransactionManager manager, Instant cutoff, int limit
    ) {
        if (cutoff == null || cutoff.getNano() % 1_000 != 0) {
            throw new IllegalArgumentException("Cutoff must be an Instant with microsecond precision");
        }
        if (limit <= 0 || limit == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Limit must be positive with room for one probe row");
        }

        return repeatableRead(manager).execute(ignored -> {
            // 기존 종료 상태 기록의 존재만 관측한다. ID 순서는 상한에서 선택을 일정하게 유지한다.
            var ids = entityManager.createQuery("""
                select c.id from ConversationEntity c
                where c.status in :terminalStatuses
                  and exists (
                    select 1 from ConversationEventEntity e
                    where e.conversationId = c.id
                      and e.kind = :statusChanged
                      and e.toStatus in :terminalStatuses
                      and e.occurredAt < :cutoff
                  )
                order by c.id
                """, Long.class)
                .setParameter("terminalStatuses", TERMINAL_STATUSES)
                .setParameter("statusChanged", ConversationEventKind.STATUS_CHANGED)
                .setParameter("cutoff", cutoff)
                .setMaxResults(limit + 1)
                .getResultList();
            if (ids.isEmpty()) {
                return new ConversationRetentionObservation(0, 0, false);
            }

            int conversationCount = Math.min(limit, ids.size());
            long messageCount = entityManager.createQuery("""
                select count(m) from MessageEntity m
                where m.conversationId in :conversationIds
                """, Long.class)
                .setParameter("conversationIds", ids.subList(0, conversationCount))
                .getSingleResult();
            return new ConversationRetentionObservation(conversationCount, messageCount, ids.size() > limit);
        });
    }

    static TransactionTemplate repeatableRead(PlatformTransactionManager manager) {
        var read = new TransactionTemplate(manager);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return read;
    }
}
