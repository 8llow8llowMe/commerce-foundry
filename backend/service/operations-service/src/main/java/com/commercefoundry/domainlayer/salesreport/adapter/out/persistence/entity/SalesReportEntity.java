package com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Persistable;

/**
 * 매출 리포트 한 건 — 기간 · 생성 방식 · 결과 JSON. 넣기만 하고 고치지 않는다(별도 생성은 새 행). 그래서 {@code @Version} 이 없고,
 * Snowflake 를 직접 넣으므로 {@link Persistable#isNew()} 를 언제나 true 로 둔다 — save 가 SELECT 하는 merge 로 가지 않는다.
 * 목록은 아이디 내림차순(만든 순서)이다 — 전체는 PK, 단위별은 {@code idx_sales_report_period_type_id} 를 탄다.
 */
@Entity
@Table(
    name = "sales_report",
    comment = "매출 리포트 — 일별 매출 요약을 기간(일 · 주 · 월)으로 합산한 결과 (같은 기간도 새 행으로 쌓는 이력)",
    indexes = @Index(name = "idx_sales_report_period_type_id", columnList = "period_type, id"),
    uniqueConstraints = @UniqueConstraint(name = SalesReportEntity.RECOVERY_RECEIPT_CONSTRAINT, columnNames = {"job_id", "recovery_receipt"}),
    check = {
        @CheckConstraint(name = "ck_sales_report_period_range", constraint = "start_date <= end_date and (job_id is null or job_id > 0)"),
        @CheckConstraint(name = "ck_sales_report_recovery_receipt",
            constraint = "recovery_receipt is null or (recovery_receipt = true and job_id is not null and generation_source = 'SCHEDULED')")
    }
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SalesReportEntity implements Persistable<Long> {

    public static final String RECOVERY_RECEIPT_CONSTRAINT = "uk_sales_report_job_id_recovery_receipt";

    @Id
    @Column(name = "id", nullable = false, comment = "매출 리포트 아이디 (Snowflake)")
    private Long id;

    @Column(name = "definition_version", nullable = false, length = 20, comment = "리포트 정의 버전 — 결과 칸 · 계산 규칙이 바뀌면 올린다")
    private String definitionVersion;

    @Column(name = "end_date", nullable = false, comment = "기간 종료일 (포함, 매장 시간대 operations.sales-report.zone)")
    private LocalDate endDate;

    @Column(name = "generated_at", nullable = false, comment = "리포트를 만든 시각")
    private Instant generatedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "generation_source", nullable = false, length = 20, comment = "생성 방식 (SCHEDULED 정기 / REQUESTED 운영자 요청)")
    private SalesReport.Source generationSource;

    @Column(name = "job_id", comment = "리포트를 만든 작업 (FK: operations.job.id). 작업 없이 만들었으면 null")
    private Long jobId;

    @Enumerated(EnumType.STRING)
    @Column(name = "period_type", nullable = false, length = 20, comment = "기간 단위 (DAILY / WEEKLY / MONTHLY)")
    private SalesReportPeriod.Type periodType;

    @Column(name = "recovery_receipt", comment = "기간이 확정된 정기 작업의 결과 확정 표식 — 같은 작업에 true 한 행, 이전 결과와 요청 생성은 null")
    private Boolean recoveryReceipt;

    // text 대신 상한 길이 varchar 다 — 스냅숏 DDL 을 H2 에 validate 하는 영속 시험이 text(H2 CLOB)와 타입을 맞추지 못할 수 있어서다
    // (legal_document_revision.body 와 같은 관례)
    @Column(name = "result_json", nullable = false, length = SalesReport.MAX_RESULT_JSON_BYTES, comment = "리포트 내용 JSON (256KiB 이하) — 통화별 합계 · 상위 상품 · 카테고리 · 결제수단 합만 있고 주문번호 · 고객 정보는 없다")
    private String resultJson;

    @Column(name = "start_date", nullable = false, comment = "기간 시작일 (포함, 매장 시간대 operations.sales-report.zone)")
    private LocalDate startDate;

    public static SalesReportEntity of(SalesReport report, boolean recoveryReceipt) {
        SalesReportEntity entity = new SalesReportEntity();
        entity.id = report.id();
        entity.definitionVersion = report.definitionVersion();
        entity.endDate = report.period().endDate();
        entity.generatedAt = report.generatedAt();
        entity.generationSource = report.source();
        entity.jobId = report.jobId();
        entity.periodType = report.period().type();
        entity.recoveryReceipt = recoveryReceipt ? Boolean.TRUE : null;
        entity.resultJson = report.resultJson();
        entity.startDate = report.period().startDate();
        return entity;
    }

    public SalesReport toDomain() {
        return new SalesReport(id, new SalesReportPeriod(periodType, startDate, endDate), generationSource, jobId, definitionVersion, resultJson, generatedAt);
    }

    /** 새 행만 넣는다 — 리포트는 고치지 않는다. */
    @Override
    public boolean isNew() {
        return true;
    }
}
