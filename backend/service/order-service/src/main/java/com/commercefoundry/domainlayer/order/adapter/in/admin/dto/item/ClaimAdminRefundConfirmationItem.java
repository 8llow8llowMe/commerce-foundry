package com.commercefoundry.domainlayer.order.adapter.in.admin.dto.item;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "수동 환불 확정의 결제 기록 결과 (#693)")
public record ClaimAdminRefundConfirmationItem(
    @Schema(description = "결제 기록 결과 — RECORDED(결제 기록에 환불을 남김 · 이미 남겨져 있었음) · ALREADY_REFUNDED(결제사 환불이 이미 처리돼 있었음 — "
        + "따로 송금했다면 이중 환불인지 확인)")
    CodeNameDescriptionMetadata outcome,

    @Schema(description = "결제 기록에 남은 환불 방법 — PG · OFF_PG. 이 값이 정본이라 요청과 다를 수 있다. ALREADY_REFUNDED 는 null", nullable = true)
    CodeNameDescriptionMetadata channel,

    @Schema(description = "결제사 잔액으로 대조한 기록인가 — true(대조함) · false(대조할 수 없는 결제라 환불일 · 이체 확인번호 근거로 남김) · null(모름. ALREADY_REFUNDED 도 null)",
        nullable = true)
    Boolean pgReconciled
) {
}
