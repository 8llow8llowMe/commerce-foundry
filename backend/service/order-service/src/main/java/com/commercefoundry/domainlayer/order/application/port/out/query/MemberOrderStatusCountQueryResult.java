package com.commercefoundry.domainlayer.order.application.port.out.query;

import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;

/** 회원 범위 주문 상태 관측(#884 BE-2) — 한 회원의 저장된 주문 상태별 주문 수 한 행 (JPQL 생성자 투영). 0 건 상태는 행이 없다. */
public record MemberOrderStatusCountQueryResult(OrderStatus status, long count) {
}
