package com.commercefoundry.domainlayer.order.adapter.in.admin.dto.item;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

public record ManualRefundReconciliationAdminItem(
    @Schema(description = "결제 원장 클레임 아이디", example = "9007199254740993") String claimId,
    @Schema(description = "결제 원장 결제 아이디", example = "9007199254740994") String paymentId,
    @Schema(description = "대조한 주문 아이디. 연결을 검증하지 못한 경우 null", example = "9007199254740995") String orderId,
    CodeNameDescriptionMetadata reason,
    Instant firstObservedAt,
    Instant lastObservedAt
) {
}
