package com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.item;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;

@Builder
@Schema(description = "탈퇴를 막는 사유와 건수")
public record WithdrawalBlockerItem(

    @Schema(
        description = "사유 코드 — ORDER_IN_PROGRESS(진행 중 주문) · ORDER_AWAITING_PURCHASE_CONFIRMATION(배송 완료 · 구매확정 대기 주문) · "
            + "CLAIM_IN_PROGRESS(진행 중 취소 · 반품) · REFUND_UNRESOLVED(환불 실패 · 운영자 확인 대기)",
        example = "ORDER_IN_PROGRESS")
    String code,

    @Schema(description = "그 사유에 해당하는 주문 수 또는 클레임 수 (1 이상)", example = "1")
    long count
) {
}
