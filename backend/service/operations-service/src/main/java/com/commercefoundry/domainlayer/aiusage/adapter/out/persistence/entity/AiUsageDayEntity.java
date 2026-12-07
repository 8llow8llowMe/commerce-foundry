package com.commercefoundry.domainlayer.aiusage.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.aiusage.domain.model.AiCost;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageCall;
import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.io.Serializable;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

@Entity
@IdClass(AiUsageDayEntity.Key.class)
@Table(name = "ai_usage_day", comment = "서울 날짜와 기능별 AI 예산 카운터 (micro-USD)",
    check = {
        @CheckConstraint(name = "ck_ai_usage_day_amounts",
            constraint = "limit_micros >= 0 and settled_micros >= 0 and reserved_micros >= settled_micros"),
        @CheckConstraint(name = "ck_ai_usage_day_currency", constraint = "cost_currency = '" + AiCost.CURRENCY + "'")
    })
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AiUsageDayEntity extends BaseEntity {

    @Id
    @Column(name = "budget_date", comment = "서울 기준 예약일")
    private LocalDate budgetDate;

    @Id
    @Column(name = "feature", length = AiUsageCall.FEATURE_MAX_LENGTH, comment = "AI 호출 기능")
    private String feature;

    @Column(name = "limit_micros", nullable = false, comment = "해당 일자 첫 승인에 적용한 한도 (micro-USD)")
    private long limitMicros;

    @Column(name = "reserved_micros", nullable = false, comment = "확정 비용과 진행 중 예약의 합계 (micro-USD)")
    private long reservedMicros;

    @Column(name = "settled_micros", nullable = false, comment = "확정 비용 합계 (micro-USD)")
    private long settledMicros;

    @Column(name = "cost_currency", nullable = false, length = 3, comment = "금액 칸의 통화 — 언제나 USD")
    private String costCurrency;

    @Version
    @Column(name = "version", nullable = false, comment = "조건부 갱신 버전")
    private Long version;

    public record Key(LocalDate budgetDate, String feature) implements Serializable {
    }
}
