package com.commercefoundry.domainlayer.order.application.info;

import com.commercefoundry.domainlayer.order.domain.model.CancellationRefundPolicy;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import java.util.Objects;

/**
 * 결제 후 고객 부분 취소 접수 결과 (#684) — 접수 · 엔진 진행 뒤 다시 읽은 클레임 · 주문 상태와 환불 내역. 고객 응답 변환(Presenter)은 PR-4b 다.
 *
 * @param created 이번 요청이 접수했는가 — false 면 같은 키 · 같은 본문의 재생이다(PR-4b 의 201 · 200 선택에만 쓴다)
 * @param orderStatus 응답 시점의 주문 상태 — 환불이 확정됐으면 결제 완료(남은 수량 출고) 또는 취소 완료, 아니면 취소 요청
 * @param claim 응답 시점의 클레임(상태 포함)
 * @param refund 이 클레임의 환불 내역 — 접수 때의 산식과 같은 값이다({@link CancellationRefundPolicy#breakdownOf})
 */
public record OrderPartialCancellationInfo(boolean created, long orderId, OrderStatus orderStatus, Claim claim, CancellationRefundPolicy.RefundBreakdown refund) {

    public OrderPartialCancellationInfo {
        Objects.requireNonNull(orderStatus, "orderStatus");
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(refund, "refund");
    }
}
