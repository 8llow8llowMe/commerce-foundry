package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationDailyMetricsEntity;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface ConversationDailyMetricsRepository extends Repository<ConversationDailyMetricsEntity, LocalDate> {

    Optional<ConversationDailyMetricsEntity> findById(LocalDate date);

    List<ConversationDailyMetricsEntity> findByMetricDateGreaterThanEqualAndMetricDateLessThan(LocalDate from, LocalDate to);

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
            unconfirmedAiClosureCandidateCount = excluded.unconfirmedAiClosureCandidateCount,
            aiUsageCapturedAt = case when asOf = excluded.asOf then aiUsageCapturedAt else null end,
            aiUsageGroups = case when asOf = excluded.asOf then aiUsageGroups else null end
        where asOf <= excluded.asOf
        """)
    void replaceUnlessNewer(LocalDate date, Instant asOf, long receivedCount, long handoffRequestedCount,
                            long resolvedCount, long closedCount, long candidateCount);
}
