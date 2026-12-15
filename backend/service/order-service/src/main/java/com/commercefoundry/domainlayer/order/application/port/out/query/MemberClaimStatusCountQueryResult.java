package com.commercefoundry.domainlayer.order.application.port.out.query;

import com.commercefoundry.domainlayer.order.domain.model.Claim;

/**
 * 회원 범위 클레임 상태 관측(#884 BE-2) — 한 회원 주문들의 클레임을 (유형, 상태, 환불 실패 코드)로 센 한 행 (JPQL 생성자 투영).
 * {@code refundFailureCode} 는 상태가 {@link Claim.Status#REFUND_FAILED} 일 때만 저장된 실패 코드이고 그 밖에는 null 이다. 원문은 분류에만 쓰고 응답에 내지 않는다.
 */
public record MemberClaimStatusCountQueryResult(Claim.Type type, Claim.Status status, String refundFailureCode, long count) {
}
