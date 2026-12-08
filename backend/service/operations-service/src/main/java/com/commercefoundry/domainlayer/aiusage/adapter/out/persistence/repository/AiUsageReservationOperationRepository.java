package com.commercefoundry.domainlayer.aiusage.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.aiusage.adapter.out.persistence.entity.AiUsageReservationOperationEntity;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageOperationDecision;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface AiUsageReservationOperationRepository extends Repository<AiUsageReservationOperationEntity, AiUsageReservationOperationEntity.Key> {

    @Modifying
    @Query("""
        insert into AiUsageReservationOperationEntity (ownerService, operationHash, inputHash, createdAt, costCurrency)
        values (:ownerService, :operationHash, :inputHash, :now, :currency)
        on conflict (ownerService, operationHash) do nothing
        """)
    int claim(String ownerService, String operationHash, String inputHash, Instant now, String currency);

    Optional<AiUsageReservationOperationEntity> findById(AiUsageReservationOperationEntity.Key id);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
        update AiUsageReservationOperationEntity o
           set o.decision = :decision, o.callId = :callId, o.period = :period,
               o.dailyBudgetDate = :budgetDate, o.estimateMicros = :estimate
         where o.ownerService = :ownerService and o.operationHash = :operationHash and o.inputHash = :inputHash and o.decision is null
        """)
    int complete(String ownerService, String operationHash, String inputHash, AiUsageOperationDecision decision, Long callId, String period,
                 LocalDate budgetDate, Long estimate);
}
