package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEventEntity;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface ConversationMetricsRepository extends Repository<ConversationEventEntity, Long> {

    String FIRST_OBSERVED_CUSTOMER_RECEIPT = """
        receipt.authorType = CUSTOMER and receipt.createdAt < :asOf
        and not exists (
            select 1 from MessageEntity earlier
            where earlier.conversationId = receipt.conversationId and earlier.authorType = CUSTOMER
              and earlier.seq < receipt.seq and earlier.createdAt < :asOf
        )
        """;

    String TERMINAL_COHORT = """
        terminal.kind = STATUS_CHANGED and terminal.toStatus in (RESOLVED, CLOSED)
        and terminal.fromStatus not in (RESOLVED, CLOSED)
        and terminal.occurredAt >= :from and terminal.occurredAt < :to and terminal.occurredAt < :asOf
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
        """;

    @Query("""
        select count(receipt.id) as receivedCount,
            coalesce(sum(case when exists (
                select 1 from ConversationEventEntity handoff
                where handoff.conversationId = receipt.conversationId
                  and handoff.kind = HANDOFF_REQUESTED and handoff.occurredAt < :asOf
            ) then 1 else 0 end), 0) as handoffRequestedCount
        from MessageEntity receipt
        where exists (select 1 from ConversationEntity conversation where conversation.id = receipt.conversationId)
          and receipt.createdAt >= :from and receipt.createdAt < :to
          and
        """ + FIRST_OBSERVED_CUSTOMER_RECEIPT)
    ReceiptCounts countReceipts(Instant from, Instant to, Instant asOf);

    String RESPONSE_SAMPLE = """
        select receipt.id as receiptId, receipt.createdAt as receivedAt, reply.createdAt as replyAt
        from MessageEntity receipt
        join ConversationEntity conversation on conversation.id = receipt.conversationId
        left join MessageEntity reply on reply.conversationId = receipt.conversationId
            and reply.seq = (
                select min(candidate.seq) from MessageEntity candidate
                where candidate.conversationId = receipt.conversationId
                  and candidate.seq > receipt.seq and candidate.createdAt < :asOf
                  and
        """;

    String RESPONSE_COHORT = """
            )
        where receipt.id > :afterReceiptId and receipt.createdAt >= :from and receipt.createdAt < :to
          and
        """ + FIRST_OBSERVED_CUSTOMER_RECEIPT + """
        order by receipt.id
        """;

    @Query(RESPONSE_SAMPLE + "candidate.authorType = AGENT " + RESPONSE_COHORT)
    List<ResponseSample> findAgentResponseSamples(Instant from, Instant to, Instant asOf, long afterReceiptId, Limit limit);

    @Query(RESPONSE_SAMPLE + """
        candidate.authorType = AI and candidate.status = COMPLETED
        and ((candidate.knowledgeDocumentId is not null and candidate.knowledgeRevisionNumber is not null)
             or (candidate.shipmentAnswer = true and conversation.memberId is not null))
        and exists (
            select 1 from MessageEntity source
            where source.id = candidate.sourceCustomerMessageId and source.conversationId = receipt.conversationId
              and source.authorType = CUSTOMER and source.seq >= receipt.seq and source.seq < candidate.seq
              and source.createdAt < :asOf
              and source.authorMemberId is not distinct from conversation.memberId
              and source.authorGuestSessionId is not distinct from conversation.guestSessionId
        )
        """ + RESPONSE_COHORT)
    List<ResponseSample> findAiResponseSamples(Instant from, Instant to, Instant asOf, long afterReceiptId, Limit limit);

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
        where exists (select 1 from ConversationEntity conversation where conversation.id = terminal.conversationId)
          and
        """ + TERMINAL_COHORT)
    TerminalCounts countTerminals(Instant from, Instant to, Instant asOf);

    @Query("""
        select count(terminal.id) as terminalCount,
            coalesce(sum(case when terminal.fromStatus = HUMAN_ACTIVE and terminal.toStatus = RESOLVED
                and terminal.actorType = ADMIN then 1 else 0 end), 0) as operatorResolvedCount,
            coalesce(sum(case when terminal.fromStatus = HUMAN_ACTIVE and terminal.toStatus = CLOSED
                and terminal.actorType = ADMIN then 1 else 0 end), 0) as operatorClosedFromHumanActiveCount,
            coalesce(sum(case when terminal.fromStatus = WAITING_AGENT and terminal.toStatus = CLOSED
                and terminal.actorType = ADMIN then 1 else 0 end), 0) as operatorClosedFromWaitingAgentCount,
            coalesce(sum(case when exists (
                select 1 from MessageEntity reply
                where reply.conversationId = terminal.conversationId and reply.authorType = AGENT
                  and reply.createdAt < :asOf
            ) then 1 else 0 end), 0) as terminalWithAgentMessageCount
        from ConversationEventEntity terminal
        where exists (select 1 from ConversationEntity conversation where conversation.id = terminal.conversationId)
          and
        """ + TERMINAL_COHORT)
    ResolutionEvidenceCounts countResolutionEvidence(Instant from, Instant to, Instant asOf);

    // PostgreSQL의 Instant 차이는 달력과 시간대 전환의 영향을 받지 않는 경과 초다.
    @Query("""
        select terminal.id as terminalId, original.guestSessionId as guestSessionId,
            terminal.occurredAt as terminalAt, case when exists (
                select 1 from ConversationEntity nextConversation
                join MessageEntity receipt on receipt.conversationId = nextConversation.id
                where nextConversation.id <> original.id
                  and (nextConversation.memberId = original.memberId or nextConversation.guestSessionId = original.guestSessionId)
                  and receipt.createdAt > terminal.occurredAt
                  and timestampdiff(second, terminal.occurredAt, receipt.createdAt) < cast(:windowSeconds as Long)
                  and
        """ + FIRST_OBSERVED_CUSTOMER_RECEIPT + """
            ) then true else false end as recontacted
        from ConversationEventEntity terminal
        join ConversationEntity original on original.id = terminal.conversationId
        where terminal.id > :afterTerminalId and terminal.occurredAt <= :latestMatureTerminal
          and
        """ + TERMINAL_COHORT + """
        order by terminal.id
        """)
    List<RecontactCandidate> findRecontactCandidates(Instant from, Instant to, Instant asOf, Instant latestMatureTerminal,
                                                    long windowSeconds, long afterTerminalId, Limit limit);

    interface RecontactCandidate {
        long getTerminalId();

        Long getGuestSessionId();

        Instant getTerminalAt();

        boolean getRecontacted();
    }

    interface ResponseSample {
        long getReceiptId();

        Instant getReceivedAt();

        Instant getReplyAt();
    }

    interface ReceiptCounts {
        long getReceivedCount();

        long getHandoffRequestedCount();
    }

    interface ResolutionEvidenceCounts {
        long getTerminalCount();

        long getOperatorResolvedCount();

        long getOperatorClosedFromHumanActiveCount();

        long getOperatorClosedFromWaitingAgentCount();

        long getTerminalWithAgentMessageCount();
    }

    interface TerminalCounts {
        long getResolvedCount();

        long getClosedCount();

        long getUnconfirmedAiClosureCandidateCount();
    }
}
