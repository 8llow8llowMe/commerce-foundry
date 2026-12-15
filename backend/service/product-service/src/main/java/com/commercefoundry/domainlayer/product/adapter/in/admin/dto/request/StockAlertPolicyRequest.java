package com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.product.application.exception.StockAlertValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

@Schema(description = "SKU 품절 임박 기준 설정")
public record StockAlertPolicyRequest(

    @Schema(description = "판매 가능 수량이 이 값 이하일 때 점검 대상 (0은 품절만)", example = "5")
    @NotNull(message = StockAlertValidationMessage.THRESHOLD_REQUIRED)
    @PositiveOrZero(message = StockAlertValidationMessage.THRESHOLD_NON_NEGATIVE)
    Long thresholdQuantity,

    @Schema(description = "판매 속도 기준 사용 여부 (선택). 켜면 재주문 추천 스냅숏이 신선할 때 적용 기준이 max(기준 수량, 재주문 시점 수량)이 된다."
        + " 빠지거나 null 이면 기존 값을 유지하고, 처음 설정하는 SKU 는 꺼짐이다", example = "true", nullable = true)
    Boolean velocityThresholdEnabled
) {
}
