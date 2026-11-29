package com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesDailyProductEntity;
import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/**
 * 일별 상품 매출. 날짜 교체의 삭제는 bulk DELETE 한 문장이다(하루 최대 통화별 1000행). 조건은 uk 의 앞 칸(sales_date)이다.
 * 리포트 읽기(#220 PR3b)는 기간 범위 조건도 uk 의 앞 칸(sales_date)이라 uk 인덱스를 탄다. 상품 합은 DB 에서 묶어 읽는다 — 날짜별 행을 메모리에 다 올리지 않는다.
 */
public interface SalesDailyProductRepository extends JpaRepository<SalesDailyProductEntity, Long> {

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from SalesDailyProductEntity p where p.salesDate = :salesDate")
    int deleteAllOfDate(LocalDate salesDate);

    List<SalesDailyProductEntity> findAllBySalesDate(LocalDate salesDate);

    /** [from, to] 안 (통화, 상품, 상품명, 최상위 카테고리)별 합. 이름 · 카테고리가 기간 중 바뀐 상품은 여러 줄이고 {@code lastSalesDate} 로 최신 줄을 고른다. */
    @Query("select p.currency as currency, p.productId as productId, p.productName as productName, p.rootCategoryId as rootCategoryId,"
        + " p.rootCategoryName as rootCategoryName, sum(p.quantity) as quantity, sum(p.lineAmount) as lineAmount, sum(p.orderCount) as orderCount,"
        + " max(p.salesDate) as lastSalesDate"
        + " from SalesDailyProductEntity p where p.salesDate between :from and :to"
        + " group by p.currency, p.productId, p.productName, p.rootCategoryId, p.rootCategoryName")
    List<ProductTotalView> sumProductsBetween(LocalDate from, LocalDate to);

    /** [from, to] 안에서 원천이 상품 행을 상한에서 자른 날짜 — 오래된 날짜 먼저. */
    @Query("select distinct p.salesDate from SalesDailyProductEntity p where p.salesDate between :from and :to and p.productsTruncated = true"
        + " order by p.salesDate")
    List<LocalDate> findTruncatedDatesBetween(LocalDate from, LocalDate to);

    /** {@link #sumProductsBetween} 의 한 줄. */
    interface ProductTotalView {

        String getCurrency();

        Long getProductId();

        String getProductName();

        Long getRootCategoryId();

        String getRootCategoryName();

        Long getQuantity();

        Long getLineAmount();

        Long getOrderCount();

        LocalDate getLastSalesDate();
    }
}
