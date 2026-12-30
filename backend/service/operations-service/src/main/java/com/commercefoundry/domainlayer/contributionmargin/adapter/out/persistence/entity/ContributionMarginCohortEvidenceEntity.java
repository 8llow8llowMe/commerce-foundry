package com.commercefoundry.domainlayer.contributionmargin.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortEvidence;
import com.commercefoundry.persistence.entity.BaseEntity;
import com.commercefoundry.shared.commerce.CurrencyCode;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Persistable;

/** 작업마다 한 번 고정하는 증거. 행이 고정 표식이므로 본문이 소실돼도 행은 남긴다. 고정한 뒤 수정하지 않아 {@code @Version}을 두지 않는다. */
@Entity
@Immutable
@Table(
    name = "contribution_margin_cohort_evidence",
    comment = "공헌이익 작업별 승인·주문 관측의 고정 증거. 행은 고정 표식, 본문은 재시도 자료",
    uniqueConstraints = @UniqueConstraint(name = ContributionMarginCohortEvidenceEntity.JOB_ID_CONSTRAINT, columnNames = "job_id"),
    check = {
        @CheckConstraint(name = "ck_contribution_margin_cohort_evidence_period", constraint = "period_from < period_to"),
        @CheckConstraint(name = "ck_contribution_margin_cohort_evidence_approval_count", constraint = "approval_count between 0 and 1000"),
        @CheckConstraint(name = "ck_contribution_margin_cohort_evidence_pinned_attempt", constraint = "pinned_attempt >= 1"),
        @CheckConstraint(name = "ck_contribution_margin_cohort_evidence_body_bytes", constraint = "body_bytes between 1 and 4194304"),
        @CheckConstraint(name = "ck_contribution_margin_cohort_evidence_body_sha256", constraint = "length(body_sha256) = 64")
    }
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ContributionMarginCohortEvidenceEntity extends BaseEntity implements Persistable<Long> {

    public static final String JOB_ID_CONSTRAINT = "uk_contribution_margin_cohort_evidence_job_id";

    @Id
    @Getter
    @Column(name = "id", comment = "고정 증거 아이디 (Snowflake)")
    private Long id;

    @Column(name = "job_id", nullable = false, comment = "증거를 고정한 작업 (FK: operations.job.id)")
    private long jobId;

    @Column(name = "job_type", nullable = false, length = 64, comment = "작업 종류")
    private String jobType;

    @Column(name = "period_from", nullable = false, comment = "승인 기간 시작 (포함, UTC)")
    private Instant periodFrom;

    @Column(name = "period_to", nullable = false, comment = "승인 기간 종료 (미포함, UTC)")
    private Instant periodTo;

    @Enumerated(EnumType.STRING)
    @Column(name = "currency", length = 3, comment = "요청 통화. 전체 통화면 null")
    private CurrencyCode currency;

    @Column(name = "request_version", nullable = false, comment = "작업 payload 버전")
    private int requestVersion;

    @Column(name = "format_version", nullable = false, comment = "증거 본문 형식 버전")
    private int formatVersion;

    @Column(name = "approval_count", nullable = false, comment = "고정한 승인 수 (주문 수와 같다)")
    private int approvalCount;

    @Column(name = "order_read_started_at", nullable = false, comment = "주문 스냅숏 조회를 시작한 시각")
    private Instant orderReadStartedAt;

    @Column(name = "pinned_attempt", nullable = false, comment = "증거를 고정한 작업 시도 번호 (감사용)")
    private int pinnedAttempt;

    @Column(name = "body_bytes", nullable = false, comment = "본문의 UTF-8 바이트 수 (4MiB 이하)")
    private int bodyBytes;

    @Column(name = "body_sha256", nullable = false, length = 64, comment = "본문 UTF-8 SHA-256")
    private String bodySha256;

    @JdbcTypeCode(SqlTypes.LONG32VARCHAR)
    @Column(name = "body_json", comment = "승인·주문 증거 JSON (회원·주소·연락처·결제키·주문번호 없음). 소실됐으면 null")
    private String bodyJson;

    public static ContributionMarginCohortEvidenceEntity of(long id, ContributionMarginCohortEvidence evidence) {
        var entity = new ContributionMarginCohortEvidenceEntity();
        entity.id = id;
        entity.jobId = evidence.jobId();
        entity.jobType = evidence.jobType();
        entity.periodFrom = evidence.from();
        entity.periodTo = evidence.to();
        entity.currency = evidence.currency();
        entity.requestVersion = evidence.requestVersion();
        entity.formatVersion = evidence.formatVersion();
        entity.approvalCount = evidence.approvalCount();
        entity.orderReadStartedAt = evidence.orderReadStartedAt();
        entity.pinnedAttempt = evidence.pinnedAttempt();
        entity.bodyBytes = evidence.bodyBytes();
        entity.bodySha256 = evidence.bodySha256();
        entity.bodyJson = evidence.bodyJson();
        return entity;
    }

    public ContributionMarginCohortEvidence toModel() {
        return new ContributionMarginCohortEvidence(jobId, jobType, periodFrom, periodTo, currency, requestVersion, formatVersion,
            approvalCount, orderReadStartedAt, pinnedAttempt, bodyBytes, bodySha256, bodyJson);
    }

    @Override
    public boolean isNew() {
        return getCreatedAt() == null;
    }
}
