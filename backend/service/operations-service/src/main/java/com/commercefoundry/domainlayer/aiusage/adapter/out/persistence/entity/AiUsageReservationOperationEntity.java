package com.commercefoundry.domainlayer.aiusage.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageOperationDecision;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiCost;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageCall;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@IdClass(AiUsageReservationOperationEntity.Key.class)
@Table(name = "ai_usage_reservation_operation", comment = "호출 소유자와 작업 키로 식별하는 최초 AI 예약 판정",
    check = {
        @CheckConstraint(name = "ck_ai_usage_reservation_operation_receipt", constraint = """
            (decision is not null and decision = 'APPROVED' and call_id is not null and period is not null and estimate_micros is not null and estimate_micros >= 0)
            or ((decision is null or decision in ('MONTH_LIMIT','DAY_LIMIT'))
                and call_id is null and period is null and estimate_micros is null and daily_budget_date is null)
            """),
        @CheckConstraint(name = "ck_ai_usage_reservation_operation_currency", constraint = "cost_currency = '" + AiCost.CURRENCY + "'")
    })
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AiUsageReservationOperationEntity {

    @Id
    @Column(name = "owner_service", length = AiUsageCall.OWNER_SERVICE_MAX_LENGTH, comment = "인증 또는 내부 진입으로 결정된 호출 소유 서비스")
    private String ownerService;

    @Id
    @Column(name = "operation_hash", length = 64, comment = "작업 키 SHA-256, 원문 미저장")
    private String operationHash;

    @Column(name = "input_hash", nullable = false, length = 67, comment = "최초 예약 입력 SHA-256과 인코딩 버전")
    private String inputHash;

    @Column(name = "created_at", nullable = false, comment = "최초 예약 판정 시각")
    private Instant createdAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "decision", length = 16, comment = "최초 예약 승인 또는 월·일 한도 거절")
    private AiUsageOperationDecision decision;

    @Column(name = "call_id", comment = "최초 승인 호출 아이디, 호출 원장 정리 뒤에도 판정에 보존")
    private Long callId;

    @Column(name = "period", length = 7, comment = "최초 승인 예약 월")
    private String period;

    @Column(name = "daily_budget_date", comment = "일 한도를 적용한 최초 서울 예약일")
    private LocalDate dailyBudgetDate;

    @Column(name = "estimate_micros", comment = "최초 승인 예상 예약액, micro-USD")
    private Long estimateMicros;

    @Column(name = "cost_currency", nullable = false, length = 3, comment = "예약액의 통화, USD")
    private String costCurrency;

    public record Key(String ownerService, String operationHash) implements Serializable {
    }
}
