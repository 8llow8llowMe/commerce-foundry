package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEventEntity;
import java.time.Instant;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface ConversationMetricsRepository extends Repository<ConversationEventEntity, Long> {

    @Query("""
        select count(receipt.id) as receivedCount,
            coalesce(sum(case when exists (
                select 1 from ConversationEventEntity handoff
                where handoff.conversationId = receipt.conversationId
                  and handoff.kind = HANDOFF_REQUESTED and handoff.occurredAt < :asOf
            ) then 1 else 0 end), 0) as handoffRequestedCount
        from MessageEntity receipt
        where receipt.authorType = CUSTOMER
          and exists (select 1 from ConversationEntity conversation where conversation.id = receipt.conversationId)
          and receipt.createdAt >= :from and receipt.createdAt < :to and receipt.createdAt < :asOf
          and not exists (
              select 1 from MessageEntity earlier
              where earlier.conversationId = receipt.conversationId and earlier.authorType = CUSTOMER
                and earlier.seq < receipt.seq and earlier.createdAt < :asOf
          )
        """)
    ReceiptCounts countReceipts(Instant from, Instant to, Instant asOf);

    @Query("""
        select coalesce(sum(case when terminal.toStatus = RESOLVED then 1 else 0 end), 0) as resolvedCount,
            coalesce(sum(case when terminal.toStatus = CLOSED then 1 else 0 end), 0) as closedCount,
            coalesce(sum(case when terminal.toStatus = RESOLVED
                and exists (
                    select 1 from MessageEntity answer
                    where answer.conversationId = terminal.conversationId and answer.authorType = AI
                      and answer.createdAt <= terminal.occurredAt
                )
                and not exists (
                    select 1 from MessageEntity reply
                    where reply.conversationId = terminal.conversationId and reply.authorType = AGENT
                      and reply.createdAt < :asOf
                )
            then 1 else 0 end), 0) as unconfirmedAiClosureCandidateCount
        from ConversationEventEntity terminal
        where terminal.kind = STATUS_CHANGED and terminal.toStatus in (RESOLVED, CLOSED)
          and terminal.fromStatus not in (RESOLVED, CLOSED)
          and terminal.occurredAt >= :from and terminal.occurredAt < :to and terminal.occurredAt < :asOf
          and exists (select 1 from ConversationEntity conversation where conversation.id = terminal.conversationId)
          and exists (
              select 1 from MessageEntity customer
              where customer.conversationId = terminal.conversationId and customer.authorType = CUSTOMER
                and customer.createdAt < :asOf
          )
          and not exists (
              select 1 from ConversationEventEntity earlier
              where earlier.conversationId = terminal.conversationId and earlier.kind = STATUS_CHANGED
                and earlier.toStatus in (RESOLVED, CLOSED) and earlier.fromStatus not in (RESOLVED, CLOSED)
                and (earlier.occurredAt < terminal.occurredAt
                     or (earlier.occurredAt = terminal.occurredAt and earlier.id < terminal.id))
          )
        """)
    TerminalCounts countTerminals(Instant from, Instant to, Instant asOf);

    interface ReceiptCounts {
        long getReceivedCount();

        long getHandoffRequestedCount();
    }

    interface TerminalCounts {
        long getResolvedCount();

        long getClosedCount();

        long getUnconfirmedAiClosureCandidateCount();
    }
}
