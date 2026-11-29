package com.commercefoundry.domainlayer.product.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.product.application.exception.StockReorderValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.PositiveOrZero;

@Schema(description = "SKU 재주문 설정. 둘 중 하나 이상 입력하고, 둘 다 지우려면 삭제를 쓴다. 보낸 값으로 전체를 바꾼다")
public record SkuReorderSettingRequest(

    @Schema(description = "납기(일): 주문부터 입고까지 걸리는 일수 1~365. 비우면 기본 납기를 쓴다", example = "14", nullable = true)
    @Min(value = 1, message = StockReorderValidationMessage.LEAD_TIME_RANGE)
    @Max(value = 365, message = StockReorderValidationMessage.LEAD_TIME_RANGE)
    Integer leadTimeDays,

    @Schema(description = "입고 예정 수량: 이미 주문해 입고를 기다리는 수량. 모르면 비워 두세요", example = "30", nullable = true)
    @PositiveOrZero(message = StockReorderValidationMessage.INCOMING_NON_NEGATIVE)
    Long incomingQuantity
) {
}
