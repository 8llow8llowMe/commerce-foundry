package com.commercefoundry.global.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 대조 불가 결제의 '환불 없음' 수동 확정 (#795, {@code order-flow-guide.md} §5 "'환불 없음' 수동 확정"). payment 의 수동 무환불 봉인은 근거 테이블 DDL
 * ({@code payment-manual-no-refund-evidence.sql})이 모든 환경에 적용되고 payment 가 #1071 이상이어야 동작하므로 기본은 꺼짐이고,
 * <b>payment 근거 DDL 확인 → order 배포(꺼짐) → FE 배포 → 켜기</b> 순서다({@code deploy-guide.md}).
 *
 * @param enabled 꺼져 있으면 수동 확정은 payment 를 부르지 않고 503 {@code ORDER_081} 이고, 일반 취소 거절의 대조 불가 결제는 기존 409 {@code ORDER_053} 그대로다.
 *     켜져 있으면 일반 취소 거절의 대조 불가 결제가 409 {@code ORDER_078}(수동 확정 안내)이다
 */
@ConfigurationProperties("order.claim.manual-no-refund")
public record ClaimManualNoRefundProperties(@DefaultValue("false") boolean enabled) {
}
