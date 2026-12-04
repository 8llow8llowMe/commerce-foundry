package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationDailyMetricsEntity;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface ConversationDailyMetricsRepository extends Repository<ConversationDailyMetricsEntity, LocalDate> {

    Optional<ConversationDailyMetricsEntity> findById(LocalDate date);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
        insert into ConversationDailyMetricsEntity (metricDate, asOf, receivedCount, handoffRequestedCount,
            resolvedCount, closedCount, unconfirmedAiClosureCandidateCount)
        values (:date, :asOf, :receivedCount, :handoffRequestedCount, :resolvedCount, :closedCount, :candidateCount)
        on conflict (metricDate) do update set
            asOf = excluded.asOf,
            receivedCount = excluded.receivedCount,
            handoffRequestedCount = excluded.handoffRequestedCount,
            resolvedCount = excluded.resolvedCount,
            closedCount = excluded.closedCount,
            unconfirmedAiClosureCandidateCount = excluded.unconfirmedAiClosureCandidateCount
        where asOf <= excluded.asOf
        """)
    int replaceUnlessNewer(LocalDate date, Instant asOf, long receivedCount, long handoffRequestedCount,
                           long resolvedCount, long closedCount, long candidateCount);
}
