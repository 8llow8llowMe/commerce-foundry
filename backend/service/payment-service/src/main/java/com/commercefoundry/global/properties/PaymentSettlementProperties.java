package com.commercefoundry.global.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * PG 정산 수집 · 대사 (#219, {@code payment-guide.md} §10).
 *
 * @param enabled 기본 false. 켜면 기동 때 정산 테이블 · 칼럼을 확인한다({@code PaymentSettlementSchemaGuard}) — 운영 DDL 을 적용한 뒤에만 켠다.
 *     정산 조회 응답 계약(미확인 가정)을 고객사 · 토스와 확인하기 전에는 켜지 않는다. 대사 실행 진입(#219 후속)도 꺼져 있으면 DB · PG 전에 거절한다
 */
@ConfigurationProperties(prefix = "payment.settlement")
public record PaymentSettlementProperties(boolean enabled) {
}
