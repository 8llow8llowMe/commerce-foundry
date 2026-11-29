package com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;

@Schema(description = "어드민 정산 불일치 항목 — 결제 기록과 결제대행사(PG) 정산 내역이 어긋난 결제 한 건")
public record SettlementMismatchAdminItem(
    @Schema(description = "불일치 아이디", example = "4611686018427387904")
    String mismatchId,

    @Schema(description = "처음 발견한 대사의 PG 매출일 (한국 시간 기준 yyyy-MM-dd). 다시 발견해도 바뀌지 않는다", example = "2026-11-20")
    LocalDate soldDate,

    @Schema(description = "결제키. 앞 8자만 보이고 나머지는 가린다", example = "tgen_20***")
    String paymentKey,

    @Schema(description = "결제 아이디. 어드민 결제 목록과 맞춰 볼 때 쓴다. 결제 기록 누락이면 null", example = "4611686018427387905", nullable = true)
    String paymentId,

    @Schema(description = "불일치 종류")
    CodeNameDescriptionMetadata type,

    @Schema(description = "처리 상태 (미해결 · 해결)")
    CodeNameDescriptionMetadata status,

    @Schema(description = "닫은 방법. 미해결이면 null", nullable = true)
    CodeNameDescriptionMetadata resolution,

    @Schema(description = "우리 결제 기록 쪽 금액. 종류마다 비교 대상이 다르다")
    MoneyItem expected,

    @Schema(description = "PG 정산 내역 쪽 금액. 취소분이 섞이면 음수일 수 있다")
    MoneyItem actual,

    @Schema(description = "마지막으로 발견한 시각(UTC)")
    Instant detectedAt,

    @Schema(description = "닫은 시각(UTC). 미해결이면 null", nullable = true)
    Instant resolvedAt,

    @Schema(description = "직접 해소(MANUAL)한 운영자가 적은 사유. 그 밖에는 null. 해소한 관리자는 내려주지 않는다(감사 로그로 추적한다)", nullable = true)
    String resolutionNote
) {
}
