package com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.salesreport.domain.model.SalesDailyReport;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Persistable;

/**
 * 일별 상품 매출 한 행 — (매장 시간대 날짜, 상품, 통화). 상품명은 집계 당시 주문 스냅숏 이름, 카테고리는 집계 시점의 현재 대표 카테고리다(미분류면 네 칸 모두 null).
 * 날짜 단위 통째 교체만 한다 — {@link SalesDailySummaryEntity} 와 같은 이유로 {@code isNew()} 가 언제나 true 다.
 */
@Entity
@Table(
    name = "sales_daily_product",
    comment = "일별 상품 매출 — 매장 시간대 날짜 · 상품 · 통화별 주문 항목 합",
    uniqueConstraints = @UniqueConstraint(name = "uk_sales_daily_product_sales_date_product_id_currency",
        columnNames = {"sales_date", "product_id", "currency"}),
    check = @CheckConstraint(
        name = "ck_sales_daily_product_non_negative",
        constraint = "product_id > 0 and quantity >= 0 and line_amount >= 0 and order_count >= 0"
    )
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SalesDailyProductEntity implements Persistable<Long> {

    @Id
    @Column(name = "id", nullable = false, comment = "일별 상품 매출 아이디 (Snowflake)")
    private Long id;

    @Column(name = "sales_date", nullable = false, comment = "매장 시간대(operations.sales-report.zone) 기준 결제 승인일")
    private LocalDate salesDate;

    @Column(name = "product_id", nullable = false, comment = "상품 (외부 FK: product-service product.id)")
    private long productId;

    @Column(name = "currency", nullable = false, length = 3, comment = "금액 칸의 통화 (ISO 4217) — 환산하지 않는다")
    private String currency;

    @Column(name = "product_name", nullable = false, length = 200, comment = "집계 당시 가장 최근 주문 항목의 주문 시점 상품명 (스냅숏)")
    private String productName;

    @Column(name = "quantity", nullable = false, comment = "주문 수량 합")
    private long quantity;

    @Column(name = "line_amount", nullable = false, comment = "줄 금액(판매가 x 수량) 합 (최소 화폐 단위, currency)")
    private long lineAmount;

    @Column(name = "order_count", nullable = false, comment = "이 상품이 담긴 주문 수")
    private long orderCount;

    @Column(name = "category_id", comment = "집계 시점의 대표 카테고리 (외부 FK: product-service category.id). null 이면 미분류")
    private Long categoryId;

    @Column(name = "category_name", length = 100, comment = "집계 시점의 대표 카테고리명. null 이면 미분류")
    private String categoryName;

    @Column(name = "root_category_id", comment = "집계 시점의 최상위 카테고리 (외부 FK: product-service category.id). null 이면 미분류")
    private Long rootCategoryId;

    @Column(name = "root_category_name", length = 100, comment = "집계 시점의 최상위 카테고리명. null 이면 미분류")
    private String rootCategoryName;

    @Column(name = "products_truncated", nullable = false, comment = "원천이 그날 상품 행을 통화별 1000행 상한에서 잘랐는가 — 날짜 단위 값을 행마다 싣는다")
    private boolean productsTruncated;

    @Column(name = "definition_version", nullable = false, length = 20, comment = "원천 주문 집계 정의 버전 (order-service sales-summary definitionVersion)")
    private String definitionVersion;

    @Column(name = "aggregated_at", nullable = false, comment = "집계 시각 — 날짜 단위 교체 때 다시 쓴다")
    private Instant aggregatedAt;

    public static SalesDailyProductEntity of(long id, SalesDailyReport report, SalesDailyReport.Product row) {
        SalesDailyProductEntity entity = new SalesDailyProductEntity();
        entity.id = id;
        entity.salesDate = report.salesDate();
        entity.productId = row.productId();
        entity.currency = row.currency();
        entity.productName = row.productName();
        entity.quantity = row.quantity();
        entity.lineAmount = row.lineAmount();
        entity.orderCount = row.orderCount();
        entity.categoryId = row.categoryId();
        entity.categoryName = row.categoryName();
        entity.rootCategoryId = row.rootCategoryId();
        entity.rootCategoryName = row.rootCategoryName();
        entity.productsTruncated = report.productsTruncated();
        entity.definitionVersion = report.definitionVersion();
        entity.aggregatedAt = report.aggregatedAt();
        return entity;
    }

    /** 새 행만 넣는다 — 날짜 교체는 지운 뒤 넣는다. */
    @Override
    public boolean isNew() {
        return true;
    }
}
