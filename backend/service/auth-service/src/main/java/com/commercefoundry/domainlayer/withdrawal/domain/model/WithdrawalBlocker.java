package com.commercefoundry.domainlayer.withdrawal.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import java.util.Optional;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 탈퇴를 막는 사유 (#884 BE-3a). 선언 순서가 응답 {@code blockers} 의 고정 순서다 — 순서를 바꾸면 API 계약이 바뀐다.
 *
 * <p>판정은 order-service 의 저장 상태 관측만 본다. 결제 원장(payment-service)은 아직 연결하지 않았다.
 * 모르는 주문 상태 · 클레임 상태 · 클레임 유형은 막는 쪽으로 센다(fail-closed) — auth 의 상태 사본이 order 보다 늦어도 탈퇴를 잘못 허락하지 않게.
 *
 * <p>표시명 · 설명은 고객 화면에 그대로 보인다(coding-conventions.md §11) — 고객 언어로 쓰고 아이디 · 금액 · 개인정보를 넣지 않는다.
 */
@Getter
@RequiredArgsConstructor
public enum WithdrawalBlocker implements CodeNameDescribable {

    /** 종결(만료 · 취소 · 구매확정 · 반품 완료)도 배송 완료도 아닌 주문. 모르는 주문 상태도 여기 센다. */
    ORDER_IN_PROGRESS("진행 중인 주문", "결제 대기 · 결제 완료 · 제작 · 출고 준비 · 배송 중이거나 취소 · 반품을 요청한 주문이 있습니다."),
    /** 배송 완료 뒤 구매확정을 기다리는 주문. {@code auth.withdrawal.block-delivered-orders} 가 켜져 있을 때만 막는다. */
    ORDER_AWAITING_PURCHASE_CONFIRMATION("구매 확정 전 주문", "배송이 완료되었지만 아직 구매 확정하지 않은 주문이 있습니다."),
    /** 접수 · 승인 단계의 클레임. 모르는 클레임 상태 · 유형도 여기 센다. */
    CLAIM_IN_PROGRESS("처리 중인 취소 · 반품", "접수되었거나 승인되어 아직 처리가 끝나지 않은 취소 · 반품 요청이 있습니다."),
    /** 환불 실패(REFUND_FAILED) 클레임. 실패 분류와 무관하게 운영자 수습 전까지 막는다. */
    REFUND_UNRESOLVED("확인이 필요한 환불", "환불이 처리되지 않아 운영자가 확인하고 있는 요청이 있습니다.");

    private final String displayName;
    private final String description;

    /**
     * 주문 상태 하나가 탈퇴를 막는 사유. 막지 않으면 비어 있다.
     *
     * @param status 관측 응답의 상태 문자열(원문)
     * @param blockDeliveredOrders 배송 완료(구매확정 대기) 주문을 막는가
     */
    public static Optional<WithdrawalBlocker> ofOrderStatus(String status, boolean blockDeliveredOrders) {
        Optional<ObservedOrderStatus> known = ObservedOrderStatus.parse(status);
        if (known.isEmpty()) {
            return Optional.of(ORDER_IN_PROGRESS);
        }
        if (known.get() == ObservedOrderStatus.DELIVERED) {
            return blockDeliveredOrders ? Optional.of(ORDER_AWAITING_PURCHASE_CONFIRMATION) : Optional.empty();
        }
        return known.get().isSettled() ? Optional.empty() : Optional.of(ORDER_IN_PROGRESS);
    }

    /**
     * 클레임 하나가 탈퇴를 막는 사유. 막지 않으면 비어 있다. 환불 실패는 유형과 무관하게 {@link #REFUND_UNRESOLVED} 다.
     *
     * @param type 관측 응답의 클레임 유형 문자열(원문)
     * @param status 관측 응답의 클레임 상태 문자열(원문)
     */
    public static Optional<WithdrawalBlocker> ofClaim(String type, String status) {
        Optional<ObservedClaimStatus> known = ObservedClaimStatus.parse(status);
        if (known.filter(ObservedClaimStatus.REFUND_FAILED::equals).isPresent()) {
            return Optional.of(REFUND_UNRESOLVED);
        }
        if (ObservedClaimType.parse(type).isEmpty() || known.isEmpty() || !known.get().isSettled()) {
            return Optional.of(CLAIM_IN_PROGRESS);
        }
        return Optional.empty();
    }
}
