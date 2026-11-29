package com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesDailyProductEntity;
import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/** 일별 상품 매출. 날짜 교체의 삭제는 bulk DELETE 한 문장이다(하루 최대 통화별 1000행). 조건은 uk 의 앞 칸(sales_date)이다. */
public interface SalesDailyProductRepository extends JpaRepository<SalesDailyProductEntity, Long> {

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from SalesDailyProductEntity p where p.salesDate = :salesDate")
    int deleteAllOfDate(LocalDate salesDate);

    List<SalesDailyProductEntity> findAllBySalesDate(LocalDate salesDate);
}
