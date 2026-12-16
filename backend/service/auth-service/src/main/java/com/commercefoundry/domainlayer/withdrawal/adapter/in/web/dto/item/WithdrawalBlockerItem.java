package com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.item;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;

@Builder
@Schema(description = "탈퇴를 막는 사유와 건수")
public record WithdrawalBlockerItem(

    @Schema(
        description = "사유 metadata — code 는 ORDER_IN_PROGRESS(진행 중인 주문) · ORDER_AWAITING_PURCHASE_CONFIRMATION(구매 확정 전 주문) · "
            + "CLAIM_IN_PROGRESS(처리 중인 취소 · 반품) · REFUND_UNRESOLVED(확인이 필요한 환불). name · description 은 고객 화면 문구다",
        example = "{\"code\": \"ORDER_IN_PROGRESS\", \"name\": \"진행 중인 주문\", "
            + "\"description\": \"결제 대기 · 결제 완료 · 제작 · 출고 준비 · 배송 중이거나 취소 · 반품을 요청한 주문이 있습니다.\"}")
    CodeNameDescriptionMetadata reason,

    @Schema(description = "그 사유에 해당하는 주문 수 또는 클레임 수 (1 이상)", example = "1")
    long count
) {
}
