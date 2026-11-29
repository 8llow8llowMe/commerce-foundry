package com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;

@Schema(description = "어드민 정산 매출일 요약 항목 — 결제대행사(PG) 매출일 하루의 원화 정산 요약")
public record SettlementDayAdminItem(
    @Schema(description = "PG 매출일 (한국 시간 기준 yyyy-MM-dd)", example = "2026-11-20")
    LocalDate soldDate,

    @Schema(description = "정산 상태 (수집 중 · 수집 완료 · 대사 완료 · 실행 실패)")
    CodeNameDescriptionMetadata status,

    @Schema(description = "마지막 수집의 거래 수", example = "42")
    int itemCount,

    @Schema(description = "마지막 수집의 거래 금액 합. 승인은 더하고 취소는 뺀다. 취소가 많은 날은 음수일 수 있다")
    MoneyItem pgAmountTotal,

    @Schema(description = "마지막 수집의 수수료 합")
    MoneyItem feeTotal,

    @Schema(description = "마지막 수집의 지급 금액 합")
    MoneyItem payOutTotal,

    @Schema(description = "마지막 대사가 본 결제들의 미해결 불일치 수", example = "0")
    int mismatchCount,

    @Schema(description = "마지막 수집 성공 시각(UTC). 한 번도 수집하지 못했으면 null", nullable = true)
    Instant collectedAt,

    @Schema(description = "마지막 대사 시각(UTC). 한 번도 대사하지 않았으면 null", nullable = true)
    Instant reconciledAt
) {
}
