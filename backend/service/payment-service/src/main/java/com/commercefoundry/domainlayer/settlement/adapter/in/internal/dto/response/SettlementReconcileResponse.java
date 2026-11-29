package com.commercefoundry.domainlayer.settlement.adapter.in.internal.dto.response;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;

@Schema(description = "PG 매출일 하루의 정산 수집 · 대사 결과. 결제키 · 주문/회원/결제 식별자는 싣지 않는다")
public record SettlementReconcileResponse(

    @Schema(description = "PG 매출일 (KST)", example = "2026-11-20")
    LocalDate soldDate,

    @Schema(description = "수집한 PG 정산 거래 수 (KRW 거래만)")
    long itemCount,

    @Schema(description = "PG 거래 금액 합계 — 승인 +, 취소 − 라 음수일 수 있다. 최소 화폐 단위 정수와 통화")
    MoneyItem pgAmountTotal,

    @Schema(description = "이번 대사가 본 결제들의 미해결(OPEN) 불일치 수")
    long mismatchCount,

    @Schema(description = "이번 대사에서 새로 열리거나 다시 열린 불일치 수")
    long newMismatchCount,

    @Schema(description = "이번 대사에서 더는 어긋나지 않아 자동으로 닫은 불일치 수")
    long autoClearedCount,

    @Schema(description = "유예 중이라 기록하지 않은 결제 수 — PG 누락(매출일 + 3일) · 원장이 앞선 취소(마지막 PG 취소 기록일 + 3일)")
    long graceDeferredCount,

    @Schema(description = "PG 승인 거래는 수집되지 않고 취소 거래만 수집돼 판정을 미룬 결제 수")
    long approvalUncollectedCount,

    @Schema(description = "우리 원장 순액이 0(전액 취소)이라 PG 누락으로 기록하지 않은 결제 수")
    long netZeroSkippedCount,

    @Schema(description = "이번 PG 응답에 없어 지운 거래 수 — 이 매출일로 저장돼 있었지만 PG 가 정산 내역에서 뺀 거래")
    long staleDeletedCount,

    @Schema(description = "매출일 정산 상태 코드 · 이름 · 설명 (대사까지 끝나면 RECONCILED)")
    CodeNameDescriptionMetadata status
) {
}
