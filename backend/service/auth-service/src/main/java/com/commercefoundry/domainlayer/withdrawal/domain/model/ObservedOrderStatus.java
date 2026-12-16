package com.commercefoundry.domainlayer.withdrawal.domain.model;

import java.util.Arrays;
import java.util.Optional;

/**
 * auth 가 아는 order-service 주문 상태 (#884 BE-3a). 정본은 order-service {@code OrderStatus} 이고 여기는 관측 응답을 읽는 쪽의 사본이다 — enum 순서도 같다.
 *
 * <p>관측 응답의 {@code orderStatusCounts} 는 모든 주문 상태를 0 건까지 싣는 완결 목록이라, 이 값 중 하나라도 빠진 응답은 계약 위반(관측 불가)이다.
 * order 가 새 상태를 더하면 auth 는 그 문자열을 모르는 상태로 받고, 탈퇴 판정에서 진행 중 주문으로 센다(fail-closed) — 사본을 갱신하기 전까지 탈퇴를 허락하지 않는다.
 *
 * <p>{@link #settled} 는 탈퇴를 막지 않는 상태다(만료 · 취소 · 구매확정 · 반품 완료). {@link #DELIVERED} 는 종결이 아니지만 구매확정 대기라 설정으로 따로 판정한다({@link WithdrawalBlocker}).
 */
public enum ObservedOrderStatus {

    PENDING_PAYMENT(false),
    EXPIRED(true),
    PAID(false),
    MAKING(false),
    PREPARING(false),
    SHIPPING(false),
    DELIVERED(false),
    PURCHASE_CONFIRMED(true),
    CANCEL_REQUESTED(false),
    CANCELED(true),
    RETURN_REQUESTED(false),
    RETURNED(true);

    private final boolean settled;

    ObservedOrderStatus(boolean settled) {
        this.settled = settled;
    }

    /**
     * 탈퇴를 막지 않는 상태인가. EXPIRED 는 늦은 결제 승인으로 PAID 가 될 수 있다 — 결제 원장을 연결하기 전의 잔여 위험이고 탈퇴 실행(BE-3b)에서 다시 본다.
     */
    public boolean isSettled() {
        return settled;
    }

    /** 관측 응답의 상태 문자열을 읽는다. 대소문자 · 공백까지 정확히 같아야 하고, 모르는 값이면 비어 있다. */
    public static Optional<ObservedOrderStatus> parse(String value) {
        return Arrays.stream(values()).filter(status -> status.name().equals(value)).findFirst();
    }
}
