package com.commercefoundry.domainlayer.withdrawal.domain.model;

import java.util.Arrays;
import java.util.Optional;

/**
 * auth 가 아는 order-service 클레임 상태 (#884 BE-3a). 정본은 order-service {@code Claim.Status} 이고 여기는 관측 응답을 읽는 쪽의 사본이다.
 *
 * <p>{@link #settled} 는 클레임 흐름이 끝나 탈퇴를 막지 않는 상태다. {@link #REFUND_FAILED} 는 운영자 수습 전까지 환불 결과가 정해지지 않아 따로 막는다
 * — 실패 분류({@code UNCONFIRMED} · {@code WAITING} · {@code OTHER})와 무관하다({@link WithdrawalBlocker#REFUND_UNRESOLVED}).
 * 모르는 상태 문자열은 진행 중 클레임으로 센다(fail-closed).
 */
public enum ObservedClaimStatus {

    REQUESTED(false),
    APPROVED(false),
    REFUNDED(true),
    COMPLETED(true),
    REJECTED(true),
    REFUND_FAILED(false),
    RESTORATION_FAILED(true);

    private final boolean settled;

    ObservedClaimStatus(boolean settled) {
        this.settled = settled;
    }

    /** 클레임 흐름이 끝났는가. {@code RESTORATION_FAILED} 는 환불이 기록된 뒤 재고 복원만 남은 운영 상태라 고객 탈퇴를 막지 않는다. */
    public boolean isSettled() {
        return settled;
    }

    /** 관측 응답의 상태 문자열을 읽는다. 정확히 같아야 하고, 모르는 값이면 비어 있다. */
    public static Optional<ObservedClaimStatus> parse(String value) {
        return Arrays.stream(values()).filter(status -> status.name().equals(value)).findFirst();
    }
}
