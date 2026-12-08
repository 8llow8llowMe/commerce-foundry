package com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.entity.PgSettlementItemEntity;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface PgSettlementItemRepository extends JpaRepository<PgSettlementItemEntity, Long> {

    /** {@code uk_pg_settlement_item_transaction_key} 로 찾는다 — upsert 의 기존 행. 호출자가 목록을 나눠 IN 절 크기를 제한한다. */
    List<PgSettlementItemEntity> findAllByTransactionKeyIn(Collection<String> transactionKeys);

    /** {@code idx_pg_settlement_item_payment_key} — 결제키의 수집된 거래 전부(매출일 무관). 호출자가 목록을 나눠 IN 절 크기를 제한한다. */
    List<PgSettlementItemEntity> findAllByPaymentKeyIn(Collection<String> paymentKeys);

    /** {@code idx_pg_settlement_item_sold_date} — 매출일 거래의 결제키(중복 없음). */
    @Query("select distinct i.paymentKey from PgSettlementItemEntity i where i.soldDate = :soldDate and i.currency = :currency")
    List<String> findPaymentKeysBySoldDate(LocalDate soldDate, CurrencyCode currency);

    /** 수집 성공 매출일과 통화의 지급 예정일별 거래 수. 지급 예정일이 없는 거래도 null 그룹에서 센다. */
    @Query("""
        select i.soldDate as soldDate, i.paidOutDate as paidOutDate, count(i) as itemCount
        from PgSettlementItemEntity i
        where i.soldDate in :soldDates and i.currency = :currency
        group by i.soldDate, i.paidOutDate
        """)
    List<PayoutDateCount> findPayoutDateCounts(Collection<LocalDate> soldDates, CurrencyCode currency);

    /** {@code idx_pg_settlement_item_sold_date} — 매출일 거래의 거래키 전부(통화 무관). 이번 수집 응답에 없는 거래를 가려낸다. */
    @Query("select i.transactionKey from PgSettlementItemEntity i where i.soldDate = :soldDate")
    List<String> findTransactionKeysBySoldDate(LocalDate soldDate);

    /**
     * 매출일 거래 중 거래키가 목록에 있는 것을 지운다 — 매출일 조건을 같이 걸어 다른 매출일로 옮겨 간 거래는 지우지 않는다. 호출자가 목록을 나눠 IN 절 크기를 제한한다.
     * 앞서 쌓인 쓰기를 먼저 내보내고, 뒤이은 조회가 지운 행을 영속성 컨텍스트에서 읽지 않게 비운다 ({@code coding-conventions.md} §9-5).
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from PgSettlementItemEntity i where i.soldDate = :soldDate and i.transactionKey in :transactionKeys")
    int deleteBySoldDateAndTransactionKeyIn(LocalDate soldDate, Collection<String> transactionKeys);

    interface PayoutDateCount {
        LocalDate getSoldDate();

        LocalDate getPaidOutDate();

        long getItemCount();
    }
}
