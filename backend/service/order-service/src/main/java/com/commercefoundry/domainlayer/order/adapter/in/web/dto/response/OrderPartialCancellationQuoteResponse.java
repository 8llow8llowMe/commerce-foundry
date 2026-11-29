package com.commercefoundry.domainlayer.order.adapter.in.web.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(description = "일부 취소 환불 미리보기 — 아무것도 바꾸지 않는다. 같은 항목으로 바로 접수하면 refund.refundAmount 가 접수 결과와 같다")
public record OrderPartialCancellationQuoteResponse(

    @Schema(description = "주문 아이디", example = "4611686018427387904")
    String orderId,

    @Schema(description = "미리 본 항목 (주문 항목 아이디 오름차순)")
    List<Item> items,

    @Schema(description = "환불 내역 — 접수 응답의 refund 와 같은 모양")
    OrderPartialCancellationResponse.Refund refund
) {

    @Schema(name = "OrderPartialCancellationQuoteResponseItem", description = "미리 본 항목")
    public record Item(

        @Schema(description = "주문 항목 아이디", example = "4611686018427387905")
        String orderItemId,

        @Schema(description = "취소할 수량", example = "1")
        int quantity
    ) {
    }
}
