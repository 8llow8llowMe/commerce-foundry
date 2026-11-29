package com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesDailySummaryEntity;
import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/** 일별 매출 요약. 날짜 교체의 삭제는 bulk DELETE 한 문장이다 — 파생 deleteBy 는 행마다 읽고 지운다. 조건은 uk 의 앞 칸(sales_date)이다. */
public interface SalesDailySummaryRepository extends JpaRepository<SalesDailySummaryEntity, Long> {

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from SalesDailySummaryEntity s where s.salesDate = :salesDate")
    int deleteAllOfDate(LocalDate salesDate);

    List<SalesDailySummaryEntity> findAllBySalesDate(LocalDate salesDate);
}
