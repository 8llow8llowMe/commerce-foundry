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
 * 일별 매출 요약 한 행 — (매장 시간대 날짜, 통화, 배송 범위). 날짜 단위 통째 교체(삭제 후 삽입)만 하고 행을 고치지 않는다.
 * 그래서 {@code @Version} 이 없고, Snowflake 를 직접 넣으므로 {@link Persistable#isNew()} 를 언제나 true 로 둔다 — save 가 행마다 SELECT 하는 merge 로 가지 않는다.
 * 대신 Spring Data {@code delete(entity)} · {@code deleteAll()} 은 새 행으로 보고 건너뛴다 — 지우기는 리포지토리의 bulk DELETE({@code deleteAllOfDate} · {@code deleteAllInBatch})만 쓴다.
 */
@Entity
@Table(
    name = "sales_daily_summary",
    comment = "일별 매출 요약 — 매장 시간대 날짜 · 통화 · 배송 범위별 결제 승인 코호트",
    uniqueConstraints = @UniqueConstraint(name = "uk_sales_daily_summary_sales_date_currency_shipping_scope",
        columnNames = {"sales_date", "currency", "shipping_scope"}),
    check = @CheckConstraint(
        name = "ck_sales_daily_summary_non_negative",
        constraint = "paid_order_count >= 0 and items_amount >= 0 and shipping_fee_amount >= 0 and gross_amount >= 0 and refunded_amount >= 0"
            + " and net_amount >= 0 and cancellation_order_count >= 0 and return_order_count >= 0"
    )
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SalesDailySummaryEntity implements Persistable<Long> {

    @Id
    @Column(name = "id", nullable = false, comment = "일별 매출 요약 아이디 (Snowflake)")
    private Long id;

    @Column(name = "sales_date", nullable = false, comment = "매장 시간대(operations.sales-report.zone) 기준 결제 승인일")
    private LocalDate salesDate;

    @Column(name = "currency", nullable = false, length = 3, comment = "금액 칸의 통화 (ISO 4217) — 환산하지 않는다")
    private String currency;

    @Column(name = "shipping_scope", nullable = false, length = 20, comment = "배송 범위 코드 (DOMESTIC / INTERNATIONAL)")
    private String shippingScope;

    @Column(name = "paid_order_count", nullable = false, comment = "결제 승인된 주문 수")
    private long paidOrderCount;

    @Column(name = "items_amount", nullable = false, comment = "상품 합계의 합 (주문 시점 스냅숏, 최소 화폐 단위, currency)")
    private long itemsAmount;

    @Column(name = "shipping_fee_amount", nullable = false, comment = "받은 배송비의 합 (주문 시점 스냅숏, 최소 화폐 단위, currency)")
    private long shippingFeeAmount;

    @Column(name = "gross_amount", nullable = false, comment = "결제 금액 합 = 상품 합계 + 배송비 (최소 화폐 단위, currency)")
    private long grossAmount;

    @Column(name = "refunded_amount", nullable = false, comment = "이 주문들의 환불 기록 클레임 환불액 합 (최소 화폐 단위, currency)")
    private long refundedAmount;

    @Column(name = "net_amount", nullable = false, comment = "순매출 = 결제 금액 합 - 환불액 합 (최소 화폐 단위, currency)")
    private long netAmount;

    @Column(name = "cancellation_order_count", nullable = false, comment = "거절되지 않은 취소 클레임이 있는 주문 수")
    private long cancellationOrderCount;

    @Column(name = "return_order_count", nullable = false, comment = "거절되지 않은 반품 클레임이 있는 주문 수")
    private long returnOrderCount;

    @Column(name = "definition_version", nullable = false, length = 20, comment = "원천 주문 집계 정의 버전 (order-service sales-summary definitionVersion)")
    private String definitionVersion;

    @Column(name = "aggregated_at", nullable = false, comment = "집계 시각 — 날짜 단위 교체 때 다시 쓴다")
    private Instant aggregatedAt;

    public static SalesDailySummaryEntity of(long id, SalesDailyReport report, SalesDailyReport.Summary row) {
        SalesDailySummaryEntity entity = new SalesDailySummaryEntity();
        entity.id = id;
        entity.salesDate = report.salesDate();
        entity.currency = row.currency();
        entity.shippingScope = row.shippingScope();
        entity.paidOrderCount = row.paidOrderCount();
        entity.itemsAmount = row.itemsAmount();
        entity.shippingFeeAmount = row.shippingFeeAmount();
        entity.grossAmount = row.grossAmount();
        entity.refundedAmount = row.refundedAmount();
        entity.netAmount = row.netAmount();
        entity.cancellationOrderCount = row.cancellationOrderCount();
        entity.returnOrderCount = row.returnOrderCount();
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
