package com.commercefoundry.domainlayer.settlementreconcile.application.port.out;

import com.commercefoundry.domainlayer.settlementreconcile.application.port.out.query.SettlementReconcileQueryResult;
import java.time.LocalDate;

/**
 * payment 의 PG 정산 수집 · 대사 실행. 한 번에 PG 매출일 하나만 부른다 — 같은 매출일을 몇 번 불러도 결과가 같다(멱등).
 * 호출 한 번이 최악 약 13분 걸리고 호출 스레드를 그동안 붙잡는다(작업 워커 스레드에서만 부른다).
 */
public interface SettlementReconcileGatewayPort {

    /**
     * @param soldDate PG 매출일(KST). payment 가 받는 범위는 어제(KST)부터 90일 전까지다
     * @throws com.commercefoundry.domainlayer.settlementreconcile.application.model.SettlementReconcileFailure
     *         진행 중 · 일시 장애 · 기능 꺼짐 · 거절. 고정 분류만 싣는다
     */
    SettlementReconcileQueryResult reconcile(LocalDate soldDate);
}
