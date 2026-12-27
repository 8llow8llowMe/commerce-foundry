package com.commercefoundry.domainlayer.cart.application.port.out;

/** 장바구니 변경과 같은 트랜잭션에서 회원별 이탈 판정 회차를 관리한다. */
public interface CartAbandonmentMutationPort {

    /**
     * 장바구니를 읽거나 쓰기 전에 회원별 행을 잠근다. 이 호출이 준비 행을 넣었으면 true다.
     *
     * @throws com.commercefoundry.domainlayer.cart.application.exception.CartException {@code CART_CONCURRENTLY_MODIFIED} — 기다리는 동안 탈퇴 정리가 행을 지웠다
     */
    boolean lockForMutation(long memberId);

    /** 실제 변경이 끝난 뒤 잠긴 행의 회차를 바꾼다. 빈 장바구니도 다음 변경에서 쓸 잠금 행을 유지한다. */
    void rotateGeneration(long memberId);

    /** 바뀐 줄이 없으면 이번 호출이 새로 만든 준비 행만 없앤다. */
    void discardProvisionalState(long memberId);

    /** 회원의 이탈 상태를 잠금 행까지 지운다. 탈퇴 정리(#1926) 전용이다 — 살아 있는 회원은 다음 변경에서 쓸 행을 남긴다. */
    void deleteState(long memberId);
}
