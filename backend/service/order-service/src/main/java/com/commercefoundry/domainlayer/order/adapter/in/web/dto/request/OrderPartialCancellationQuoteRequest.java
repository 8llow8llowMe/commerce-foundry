package com.commercefoundry.domainlayer.order.adapter.in.web.dto.request;

import com.commercefoundry.domainlayer.order.adapter.in.web.dto.request.OrderPartialCancellationRequest.Item;
import com.commercefoundry.domainlayer.order.application.command.OrderPartialCancellationQuoteCommand;
import com.commercefoundry.domainlayer.order.application.exception.OrderValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 결제 후 고객 일부 취소의 환불 미리보기 (#684 PR-4b). 항목 모양 · 검증은 접수({@link OrderPartialCancellationRequest.Item})와 같다. */
@Schema(description = "일부 취소 환불 미리보기 — 고른 상품 · 수량을 취소하면 얼마를 돌려받는지 계산만 한다")
public record OrderPartialCancellationQuoteRequest(

    @Schema(description = "취소할 주문 항목 (1~50개, 같은 항목은 한 번만)")
    @NotEmpty(message = OrderValidationMessage.ITEMS_REQUIRED)
    @Size(max = 50, message = OrderValidationMessage.ITEMS_SIZE_MAX)
    List<@NotNull(message = OrderValidationMessage.ITEM_REQUIRED) @Valid Item> items
) {

    public OrderPartialCancellationQuoteCommand toCommand(long memberId, long orderId) {
        return new OrderPartialCancellationQuoteCommand(memberId, orderId, items.stream().map(Item::toCommand).toList());
    }
}
