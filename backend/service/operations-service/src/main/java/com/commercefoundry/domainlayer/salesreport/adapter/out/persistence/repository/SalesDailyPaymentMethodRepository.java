package com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesDailyPaymentMethodEntity;
import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/** 일별 결제수단 정상 승인. 날짜 교체의 삭제는 bulk DELETE 한 문장이다. 조건은 uk 의 앞 칸(sales_date)이다. */
public interface SalesDailyPaymentMethodRepository extends JpaRepository<SalesDailyPaymentMethodEntity, Long> {

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from SalesDailyPaymentMethodEntity m where m.salesDate = :salesDate")
    int deleteAllOfDate(LocalDate salesDate);

    List<SalesDailyPaymentMethodEntity> findAllBySalesDate(LocalDate salesDate);
}
