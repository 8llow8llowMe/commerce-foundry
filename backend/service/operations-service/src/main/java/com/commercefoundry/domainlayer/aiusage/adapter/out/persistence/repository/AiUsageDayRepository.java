package com.commercefoundry.domainlayer.aiusage.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.aiusage.adapter.out.persistence.entity.AiUsageDayEntity;
import java.time.Instant;
import java.time.LocalDate;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface AiUsageDayRepository extends Repository<AiUsageDayEntity, AiUsageDayEntity.Key> {

    @Modifying
    @Query("""
        insert into AiUsageDayEntity (budgetDate, feature, limitMicros, reservedMicros, settledMicros, costCurrency, createdAt, updatedAt, version)
        values (:budgetDate, :feature, :limitMicros, 0L, 0L, :costCurrency, :now, :now, 0L)
        on conflict (budgetDate, feature) do nothing
        """)
    void openIfAbsent(LocalDate budgetDate, String feature, long limitMicros, String costCurrency, Instant now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
        update AiUsageDayEntity d
           set d.reservedMicros = d.reservedMicros + :estimateMicros, d.updatedAt = :now, d.version = d.version + 1
         where d.budgetDate = :budgetDate and d.feature = :feature and d.limitMicros > 0
           and d.reservedMicros <= d.limitMicros - :estimateMicros
        """)
    int reserve(LocalDate budgetDate, String feature, long estimateMicros, Instant now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
        update AiUsageDayEntity d
           set d.reservedMicros = d.reservedMicros - :estimateMicros + :actualMicros,
               d.settledMicros = d.settledMicros + :actualMicros, d.updatedAt = :now, d.version = d.version + 1
         where d.budgetDate = :budgetDate and d.feature = :feature and d.reservedMicros - d.settledMicros >= :estimateMicros
        """)
    int settle(LocalDate budgetDate, String feature, long estimateMicros, long actualMicros, Instant now);
}
