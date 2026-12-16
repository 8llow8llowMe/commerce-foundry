package com.commercefoundry.global.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * 회원 탈퇴 설정 (#884).
 *
 * @param blockDeliveredOrders 배송 완료(구매확정 대기) 주문이 있으면 탈퇴를 막는가. 기본 켬 — 끄면 배송 완료 주문은 탈퇴 판정에서 막지 않는다
 *     (반품 · 교환 접수 기간이 남은 주문을 탈퇴로 끊어도 되는 운영 정책일 때만 끈다)
 */
@Validated
@ConfigurationProperties(prefix = "auth.withdrawal")
public record WithdrawalProperties(@DefaultValue("true") boolean blockDeliveredOrders) {
}
