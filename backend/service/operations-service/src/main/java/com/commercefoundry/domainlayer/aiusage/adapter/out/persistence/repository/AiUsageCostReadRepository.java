package com.commercefoundry.domainlayer.aiusage.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.aiusage.adapter.out.persistence.entity.AiUsageCallEntity;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageStatus;
import jakarta.persistence.QueryHint;
import java.time.Instant;
import java.util.stream.Stream;
import org.hibernate.jpa.HibernateHints;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.Repository;

public interface AiUsageCostReadRepository extends Repository<AiUsageCallEntity, Long> {

    String COST_ROWS = """
        select c.calledAt as calledAt, c.settledAt as settledAt, c.status as status, c.provider as provider,
               c.model as model, c.requestedModel as requestedModel, c.costCurrency as costCurrency,
               c.estimateCostMicros as estimateCostMicros, c.costMicros as costMicros,
               c.inputTokens as inputTokens, c.outputTokens as outputTokens,
               c.cacheCreationInputTokens as cacheCreationInputTokens, c.cacheReadInputTokens as cacheReadInputTokens
          from AiUsageCallEntity c
        """;

    @QueryHints(@QueryHint(name = HibernateHints.HINT_FETCH_SIZE, value = "512"))
    @Query(COST_ROWS + """
         where c.calledAt >= :from and c.calledAt < :to and c.feature = :feature and c.ownerService = :ownerService
        """)
    Stream<CostRow> streamDailyCostRows(Instant from, Instant to, String feature, String ownerService);

    @QueryHints(@QueryHint(name = HibernateHints.HINT_FETCH_SIZE, value = "512"))
    @Query(COST_ROWS + """
         where c.period = :period and c.calledAt < :cutoff and c.feature = :feature and c.ownerService = :ownerService
        """)
    Stream<CostRow> streamMonthlyCostRows(String period, Instant cutoff, String feature, String ownerService);

    interface CostRow {
        Instant getCalledAt();

        Instant getSettledAt();

        AiUsageStatus getStatus();

        String getProvider();

        String getModel();

        String getRequestedModel();

        String getCostCurrency();

        long getEstimateCostMicros();

        Long getCostMicros();

        long getInputTokens();

        long getOutputTokens();

        long getCacheCreationInputTokens();

        long getCacheReadInputTokens();
    }
}
