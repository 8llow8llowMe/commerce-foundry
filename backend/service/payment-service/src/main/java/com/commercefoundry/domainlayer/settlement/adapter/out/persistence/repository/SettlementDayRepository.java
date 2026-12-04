package com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.entity.SettlementDayEntity;
import com.commercefoundry.shared.commerce.CurrencyCode;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;

public interface SettlementDayRepository extends JpaRepository<SettlementDayEntity, Long> {

    /**
     * {@code uk_settlement_day_sold_date_currency} 로 매출일 · 통화 행을 잠가 읽는다 — PostgreSQL {@code for no key update nowait}({@code lock.timeout=0}).
     * 같은 매출일의 다른 실행이 잡고 있으면 기다리지 않고 바로 실패한다 ({@code coding-conventions.md} §9-1 비관적 잠금, support 비회원 자격의 NOWAIT 선례).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "0"))
    @Query("select d from SettlementDayEntity d where d.soldDate = :soldDate and d.currency = :currency")
    Optional<SettlementDayEntity> findBySoldDateAndCurrencyForUpdate(LocalDate soldDate, CurrencyCode currency);

    /**
     * 어드민 요약 목록 (#219 PR3a) — 매출일 범위(양 끝 포함) · 통화, 매출일 내림차순. {@code uk_settlement_day_sold_date_currency} 의 앞 칸(sold_date)이 범위를 덮으므로
     * 인덱스를 더하지 않는다. 호출자가 기간을 92일 이하로 묶어 행 수가 최대 92 다.
     */
    List<SettlementDayEntity> findAllBySoldDateBetweenAndCurrencyOrderBySoldDateDesc(LocalDate from, LocalDate to, CurrencyCode currency);

    /**
     * 결제별 수수료 확정 판정 (#362) — 매출일 목록 · 통화의 행을 잠그지 않고 읽는다. {@code uk_settlement_day_sold_date_currency} 가 (sold_date, currency)를 덮는다.
     * 호출자가 목록을 나눠 IN 절 크기를 제한한다.
     */
    List<SettlementDayEntity> findAllBySoldDateInAndCurrency(Collection<LocalDate> soldDates, CurrencyCode currency);
}
