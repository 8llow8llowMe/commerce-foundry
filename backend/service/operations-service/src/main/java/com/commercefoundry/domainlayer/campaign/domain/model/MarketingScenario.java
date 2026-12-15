package com.commercefoundry.domainlayer.campaign.domain.model;

/**
 * 자동 마케팅 시나리오 (#230 PR-C1). <b>모두 광고성 정보로 본다</b> — 발송 예약 · 실행 모두 광고성 정보 수신 동의(MARKETING)가 있어야 한다.
 * 재입고 알림처럼 고객이 신청한 정보성 안내로 볼 수 있는 시나리오도 법무 확인 전까지는 광고성으로 다룬다(중추 결정, 보수적).
 * 정보성 분류가 확정되면 시나리오별 플래그로 연다.
 *
 * <p>트리거 이벤트의 {@code scenario} 문자열이 이 이름이다. 모르는 이름은 계약 위반이라 DLT 다.
 */
public enum MarketingScenario {
    /** 장바구니 이탈 리마인드 — 발행은 order(#839) */
    ABANDONED_CART,
    /** 재입고 알림 — 발행은 product(#229) */
    RESTOCK,
    /** 신상품 알림 */
    NEW_PRODUCT,
    /** 생일 쿠폰 */
    BIRTHDAY_COUPON,
    /** 첫 구매 쿠폰 */
    FIRST_PURCHASE_COUPON,
    /** 재구매 쿠폰 */
    REPURCHASE_COUPON;

    /**
     * 쿠폰 발급이 전제인 시나리오인가 (#230). 쿠폰 발급 원천 · 할인 조건 · 예산 · 발급과 안내의 순서가 확정되지 않아
     * 이 시나리오는 예약하지 않고, 이미 예약된 건도 실행에서 채널을 부르지 않는다 — 쿠폰 없는 쿠폰 안내가 나가지 않게 한다.
     * 새 시나리오를 더하면 여기서 컴파일이 멈춘다 — 쿠폰 전제인지 정한다.
     */
    public boolean requiresCouponIssuance() {
        return switch (this) {
            case BIRTHDAY_COUPON, FIRST_PURCHASE_COUPON, REPURCHASE_COUPON -> true;
            case ABANDONED_CART, RESTOCK, NEW_PRODUCT -> false;
        };
    }
}
