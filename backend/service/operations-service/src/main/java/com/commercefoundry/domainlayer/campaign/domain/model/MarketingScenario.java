package com.commercefoundry.domainlayer.campaign.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 자동 마케팅 시나리오 (#230 PR-C1). <b>모두 광고성 정보로 본다</b> — 발송 예약 · 실행 모두 광고성 정보 수신 동의(MARKETING)가 있어야 한다.
 * 재입고 알림처럼 고객이 신청한 정보성 안내로 볼 수 있는 시나리오도 법무 확인 전까지는 광고성으로 다룬다(중추 결정, 보수적).
 * 정보성 분류가 확정되면 시나리오별 플래그로 연다.
 *
 * <p>트리거 이벤트의 {@code scenario} 문자열이 이 이름이다. 모르는 이름은 계약 위반이라 DLT 다.
 */
@Getter
@RequiredArgsConstructor
public enum MarketingScenario implements CodeNameDescribable {
    /** 장바구니 이탈 리마인드 — 발행은 order(#839) */
    ABANDONED_CART("장바구니 이탈", "장바구니에 담아 둔 상품을 다시 알립니다."),
    /** 재입고 알림 — 발행은 product(#229) */
    RESTOCK("재입고 알림", "품절됐던 상품이 다시 들어온 것을 알립니다."),
    /** 신상품 알림 */
    NEW_PRODUCT("신상품 알림", "새로 공개한 상품을 알립니다. 발송 조건이 정해지지 않아 아직 활성화할 수 없습니다."),
    /** 생일 쿠폰 */
    BIRTHDAY_COUPON("생일 쿠폰", "생일을 맞은 고객에게 쿠폰을 안내합니다. 쿠폰 발급 조건이 정해지지 않아 아직 활성화할 수 없습니다."),
    /** 첫 구매 쿠폰 */
    FIRST_PURCHASE_COUPON("첫 구매 쿠폰", "첫 구매를 위한 쿠폰을 안내합니다. 쿠폰 발급 조건이 정해지지 않아 아직 활성화할 수 없습니다."),
    /** 재구매 쿠폰 */
    REPURCHASE_COUPON("재구매 쿠폰", "다시 구매할 때 쓰는 쿠폰을 안내합니다. 쿠폰 발급 조건이 정해지지 않아 아직 활성화할 수 없습니다.");

    private final String displayName;
    private final String description;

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

    /**
     * 트리거가 오면 발송을 예약하는 시나리오인가 (#230) — 캠페인은 이 시나리오만 활성화할 수 있다. 예약 진입점({@code MarketingTriggerFacade})이
     * 건너뛰는 시나리오의 정확히 반대다. 실제 진입점의 결과와 같은지 {@code MarketingDeliveryFlowTest} 가 전 시나리오로 비교한다. 새 시나리오를 더하면 여기서 컴파일이 멈춘다.
     */
    public boolean reservable() {
        return switch (this) {
            case ABANDONED_CART, RESTOCK -> true;
            case NEW_PRODUCT, BIRTHDAY_COUPON, FIRST_PURCHASE_COUPON, REPURCHASE_COUPON -> false;
        };
    }
}
