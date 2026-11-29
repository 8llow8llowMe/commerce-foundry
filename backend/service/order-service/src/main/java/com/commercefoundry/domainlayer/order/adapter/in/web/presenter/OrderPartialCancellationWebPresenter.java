package com.commercefoundry.domainlayer.order.adapter.in.web.presenter;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.domainlayer.order.adapter.in.web.dto.response.OrderPartialCancellationQuoteResponse;
import com.commercefoundry.domainlayer.order.adapter.in.web.dto.response.OrderPartialCancellationResponse;
import com.commercefoundry.domainlayer.order.application.info.OrderPartialCancellationInfo;
import com.commercefoundry.domainlayer.order.application.info.OrderPartialCancellationQuoteInfo;
import com.commercefoundry.domainlayer.order.domain.model.CancellationRefundPolicy;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import org.springframework.stereotype.Component;

/**
 * 결제 후 고객 부분 취소 (#684 PR-4b) — 접수 · 미리보기 Info → 고객 응답. 식별자 {@code long → String}, 상태 · 사유 enum → metadata, 환불 내역 → {@link MoneyItem}
 * 을 여기서 바꾼다. 결제 아이디 · 실패 코드 · 멱등 키 · 버전은 내지 않는다.
 */
@Component
public class OrderPartialCancellationWebPresenter {

    public OrderPartialCancellationResponse toResponse(OrderPartialCancellationInfo info) {
        Claim claim = info.claim();
        return new OrderPartialCancellationResponse(String.valueOf(claim.id()), String.valueOf(info.orderId()), info.orderStatus().toMetadata(),
            claim.status().toMetadata(), claim.items().stream()
                .map(item -> new OrderPartialCancellationResponse.Item(String.valueOf(item.orderItemId()), item.quantity(), item.reason().toMetadata())).toList(),
            toRefund(info.refund()), claim.requestedAt());
    }

    public OrderPartialCancellationQuoteResponse toQuoteResponse(OrderPartialCancellationQuoteInfo info) {
        return new OrderPartialCancellationQuoteResponse(String.valueOf(info.orderId()), info.quantities().entrySet().stream()
            .map(entry -> new OrderPartialCancellationQuoteResponse.Item(String.valueOf(entry.getKey()), entry.getValue())).toList(), toRefund(info.refund()));
    }

    /** 환불 내역 — 네 칸 모두 같은 주문 통화다. 환불액은 내역 합({@link CancellationRefundPolicy.RefundBreakdown#amount()})이다. */
    private static OrderPartialCancellationResponse.Refund toRefund(CancellationRefundPolicy.RefundBreakdown refund) {
        String currency = refund.currency().name();
        return new OrderPartialCancellationResponse.Refund(MoneyItem.of(refund.itemsAmount(), currency), MoneyItem.of(refund.shippingFeeRefund(), currency),
            MoneyItem.of(refund.shippingFeeRecharge(), currency), MoneyItem.of(refund.amount(), currency));
    }
}
