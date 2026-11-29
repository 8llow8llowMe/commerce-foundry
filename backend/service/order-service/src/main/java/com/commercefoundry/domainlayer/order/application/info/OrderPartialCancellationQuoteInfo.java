package com.commercefoundry.domainlayer.order.application.info;

import com.commercefoundry.domainlayer.order.domain.model.CancellationRefundPolicy;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * 결제 후 고객 부분 취소의 환불 미리보기 결과 (#684 PR-4b) — 접수 tx1 과 같은 판정 · 같은 산식({@link CancellationRefundPolicy#breakdown})으로 낸 값이다.
 * 같은 시점에 같은 항목으로 접수하면 {@code refund.amount()} 가 접수의 예상 환불액 대조({@code ORDER_051})를 통과한다.
 *
 * @param quantities 취소할 주문 항목 아이디 → 수량(항목 아이디 오름차순 — 접수된 클레임 항목과 같은 순서)
 * @param refund 환불 내역 — 0 보다 크다(0 이하는 판정에서 {@code ORDER_050})
 */
public record OrderPartialCancellationQuoteInfo(long orderId, SortedMap<Long, Integer> quantities, CancellationRefundPolicy.RefundBreakdown refund) {

    public OrderPartialCancellationQuoteInfo {
        quantities = Collections.unmodifiableSortedMap(new TreeMap<>(Objects.requireNonNull(quantities, "quantities")));
        Objects.requireNonNull(refund, "refund");
    }

    /** 요청 순서의 항목 맵에서 만든다 — 응답 순서는 항목 아이디 오름차순이다. */
    public static OrderPartialCancellationQuoteInfo of(long orderId, Map<Long, Integer> quantities, CancellationRefundPolicy.RefundBreakdown refund) {
        return new OrderPartialCancellationQuoteInfo(orderId, new TreeMap<>(quantities), refund);
    }
}
