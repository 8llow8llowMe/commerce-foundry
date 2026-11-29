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
 * 일별 결제수단 정상 승인 한 행 — (매장 시간대 날짜, 통화, 결제수단 코드). 최초 승인 원금이라 취소 뒤에도 줄지 않는다 — 순매출이 아니다.
 * 날짜 단위 통째 교체만 한다 — {@link SalesDailySummaryEntity} 와 같은 이유로 {@code isNew()} 가 언제나 true 다.
 */
@Entity
@Table(
    name = "sales_daily_payment_method",
    comment = "일별 결제수단별 정상 승인 — 매장 시간대 날짜 · 통화 · 결제수단별 최초 승인 원금 (순매출 아님)",
    uniqueConstraints = @UniqueConstraint(name = "uk_sales_daily_payment_method_sales_date_currency_method",
        columnNames = {"sales_date", "currency", "method"}),
    check = @CheckConstraint(
        name = "ck_sales_daily_payment_method_non_negative",
        constraint = "approval_count >= 0 and gross_approved_amount >= 0"
    )
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SalesDailyPaymentMethodEntity implements Persistable<Long> {

    @Id
    @Column(name = "id", nullable = false, comment = "일별 결제수단 승인 아이디 (Snowflake)")
    private Long id;

    @Column(name = "sales_date", nullable = false, comment = "매장 시간대(operations.sales-report.zone) 기준 PG 승인일")
    private LocalDate salesDate;

    @Column(name = "currency", nullable = false, length = 3, comment = "금액 칸의 통화 (ISO 4217) — 환산하지 않는다")
    private String currency;

    @Column(name = "method", nullable = false, length = 30, comment = "결제수단 코드 (payment-service PaymentMethod, 예: CARD)")
    private String method;

    @Column(name = "approval_count", nullable = false, comment = "정상 승인된 결제 시도 건수")
    private long approvalCount;

    @Column(name = "gross_approved_amount", nullable = false, comment = "최초 승인 원금 합 — 취소 뒤에도 줄지 않는다 (최소 화폐 단위, currency)")
    private long grossApprovedAmount;

    @Column(name = "aggregated_at", nullable = false, comment = "집계 시각 — 날짜 단위 교체 때 다시 쓴다")
    private Instant aggregatedAt;

    public static SalesDailyPaymentMethodEntity of(long id, SalesDailyReport report, SalesDailyReport.PaymentMethod row) {
        SalesDailyPaymentMethodEntity entity = new SalesDailyPaymentMethodEntity();
        entity.id = id;
        entity.salesDate = report.salesDate();
        entity.currency = row.currency();
        entity.method = row.method();
        entity.approvalCount = row.approvalCount();
        entity.grossApprovedAmount = row.grossApprovedAmount();
        entity.aggregatedAt = report.aggregatedAt();
        return entity;
    }

    /** 새 행만 넣는다 — 날짜 교체는 지운 뒤 넣는다. */
    @Override
    public boolean isNew() {
        return true;
    }
}
