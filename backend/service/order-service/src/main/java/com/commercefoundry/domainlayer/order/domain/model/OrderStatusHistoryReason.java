package com.commercefoundry.domainlayer.order.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import java.util.Arrays;
import java.util.Optional;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 시스템 · 연동 · 고객 동작이 주문 상태 이력에 남기는 사유 코드와 그 업무 문구 (#883). 저장 값({@code order_status_history.reason})은 코드 그대로다 —
 * 어드민 응답만 이 문구로 바꿔 내린다. 코드를 바꾸거나 지우지 않는다(더하기만 한다 — 이미 쌓인 이력이 문구를 잃는다).
 *
 * <p>운영자가 직접 적은 사유({@link StatusChangedBy#ADMIN})는 자유 입력이라 여기서 찾지 않는다. 고객 취소 사유는 {@link OrderCancelReason} 이다.
 */
@Getter
@RequiredArgsConstructor
public enum OrderStatusHistoryReason implements CodeNameDescribable {

    PAYMENT_TIMEOUT("결제 기한 지남", "결제 기한 안에 결제하지 않아 주문이 자동으로 만료됐습니다."),
    PAYMENT_APPROVED("결제 완료 확인", "결제사에서 결제 승인을 확인했습니다."),
    SHIPMENT_REGISTERED("송장 등록", "송장이 등록되어 출고됐습니다."),
    DELIVERY_COMPLETED("배송 완료 확인", "택배사 배송 완료가 확인됐습니다."),
    AUTO_PURCHASE_CONFIRMATION("자동 구매 확정", "배송 완료 뒤 정해진 기간이 지나 자동으로 구매 확정됐습니다."),
    CUSTOMER_PURCHASE_CONFIRMATION("고객 구매 확정", "고객이 직접 구매를 확정했습니다."),
    CUSTOMER_RETURN_REQUESTED("고객 반품 요청", "고객이 반품을 요청했습니다."),
    CANCELLATION_REFUNDED("취소 환불 완료", "취소 금액 환불이 끝나 주문 전체가 취소됐습니다."),
    PARTIAL_CANCELLATION_REFUNDED("부분 취소 환불 완료", "일부 상품의 취소 금액 환불이 끝나 남은 상품으로 주문을 이어갑니다."),
    RETURN_REFUNDED("반품 환불 완료", "반품 금액 환불이 끝나 주문을 정리했습니다.");

    private final String displayName;
    private final String description;

    /**
     * 이력 한 줄의 사유 코드를 업무 문구로 찾는다. 운영자가 적은 사유 · 사유 없음 · 모르는 코드는 빈 값이다 — 호출 쪽은 저장된 문자열을 그대로 쓴다.
     *
     * @param changedBy 바꾼 주체. {@link StatusChangedBy#ADMIN} 이면 언제나 자유 입력이다
     */
    public static Optional<CodeNameDescribable> describe(StatusChangedBy changedBy, String reason) {
        if (reason == null || changedBy == null || changedBy == StatusChangedBy.ADMIN) {
            return Optional.empty();
        }
        return Arrays.stream(values()).filter(value -> value.name().equals(reason)).<CodeNameDescribable>map(value -> value).findFirst()
            .or(() -> Arrays.stream(OrderCancelReason.values()).filter(value -> value.name().equals(reason)).<CodeNameDescribable>map(value -> value)
                .findFirst());
    }
}
