package com.commercefoundry.domainlayer.order.application.command;

import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimItem;
import com.commercefoundry.domainlayer.order.domain.model.OrderCancelReason;
import com.commercefoundry.shared.commerce.Money;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 결제 후 고객 부분 취소 접수 (#684, {@code order-flow-guide.md} §1-4 "접수"). 항목 값(주문에 있는가 · 1 이상 · 중복)은 여기서 거르지 않는다 — 주문 잠금 안에서
 * {@code ORDER_047} 로 판정한다(고객 API 의 필드 검증 {@code ORDER_1xx} 는 요청 DTO 가 먼저 한다).
 *
 * @param requestKey 고객 {@code Idempotency-Key} — 주문 안에서 클레임 하나를 가리킨다({@code uk_claim_order_id_request_key})
 * @param expectedRefund 고객이 미리보기({@code .../partial-cancellations/quotes})에서 본 환불액 · 통화. 없으면 대조하지 않는다 — 있으면 다시 계산한 값 · 주문 통화와
 *     다를 때 {@code ORDER_051}
 */
public record OrderPartialCancellationCommand(
    long memberId, long orderId, UUID requestKey, OrderCancelReason reason, List<Item> items, Money expectedRefund
) {

    public OrderPartialCancellationCommand {
        Objects.requireNonNull(requestKey, "requestKey");
        Objects.requireNonNull(reason, "reason");
        items = List.copyOf(Objects.requireNonNull(items, "items"));
    }

    /** 이번에 취소할 항목별 수량 — 항목 판정({@code ORDER_047}: 중복 없음 · 1 이상)을 통과한 뒤에만 부른다. */
    public Map<Long, Integer> quantities() {
        return quantitiesOf(items);
    }

    /** 항목 목록 → 항목별 수량(요청 순서). 미리보기 · 접수가 같은 변환을 쓴다. */
    public static Map<Long, Integer> quantitiesOf(List<Item> items) {
        Map<Long, Integer> quantities = new LinkedHashMap<>();
        items.forEach(item -> quantities.put(item.orderItemId(), item.quantity()));
        return quantities;
    }

    /**
     * 같은 키로 이미 접수된 클레임과 같은 본문인가 — 재생 판정. 항목 · 수량(순서 무관) · 사유가 같고, 예상 환불액을 보냈다면 저장된 환불액 · 통화와 같아야 한다.
     * 저장 식별자는 비교하지 않는다. 결제 후 취소 클레임이 아니면(같은 키의 반품) 다른 본문이다.
     */
    public boolean matches(Claim claim) {
        Objects.requireNonNull(claim, "claim");
        if (claim.type() != Claim.Type.CANCELLATION) {
            return false;
        }
        ClaimItem.Reason itemReason = ClaimItem.Reason.of(reason);
        if (claim.items().stream().anyMatch(item -> item.reason() != itemReason)) {
            return false;
        }
        List<Item> stored = claim.items().stream().map(item -> new Item(item.orderItemId(), item.quantity())).toList();
        List<Item> requested = items.stream().sorted(Comparator.comparingLong(Item::orderItemId).thenComparingInt(Item::quantity)).toList();
        return requested.equals(stored) && (expectedRefund == null || expectedRefund.equals(claim.expectedRefund()));
    }

    /** 취소할 주문 항목과 수량 — 값 판정은 접수가 한다. 미리보기({@link OrderPartialCancellationQuoteCommand})도 같은 항목 모양을 쓴다. */
    public record Item(long orderItemId, int quantity) {
    }
}
