package com.commercefoundry.domainlayer.settlement.application.port.out;

import com.commercefoundry.domainlayer.settlement.domain.model.PgSettlementItem;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/** PG 정산 거래 저장소 (#219). 호출자의 트랜잭션 안에서 돈다. 조회는 IN 절 · 매출일 한 번씩이다. */
public interface SettlementItemRepositoryPort {

    /**
     * 거래키 기준 upsert — 없는 거래는 새 행(아이디는 어댑터가 Snowflake 로 만든다), 있는 거래는 내용이 달라졌을 때만 이번 수집 값으로 바꾼다
     * (같은 내용이면 수집 시각도 그대로다). 바로 flush 한다.
     *
     * @throws com.commercefoundry.domainlayer.settlement.application.exception.SettlementException 409 {@code SETTLEMENT_002} — 같은 거래키를 다른 실행이 먼저 넣었거나
     *     잠금 충돌(교착 포함)이다
     */
    void upsertAll(Collection<PgSettlementItem> items, Instant collectedAt);

    /**
     * 매출일 {@code soldDate} 의 거래를 이번 수집 응답 {@code items} 로 맞춘다 — 저장된 그 매출일 거래(통화 무관) 중 응답에 거래키가 없는 것을 지우고, 응답은
     * {@link #upsertAll} 로 넣는다. PG 가 정산 내역에서 뺀 거래가 다음 대사에 남지 않게 한다. 다른 매출일로 저장된 거래는 지우지 않는다. 바로 flush 한다.
     * 응답이 비어 있으면 그 매출일 거래를 모두 지운다 — 빈 응답을 믿을지는 호출자가 정한다.
     *
     * @param items 매출일 {@code soldDate} 를 PG 에 물어 받은 거래 전부(모든 페이지)
     * @return 지운 거래 수 — 요약 · 로그용
     * @throws com.commercefoundry.domainlayer.settlement.application.exception.SettlementException 409 {@code SETTLEMENT_002} — {@link #upsertAll} 과 같다
     */
    int replaceSoldDate(LocalDate soldDate, Collection<PgSettlementItem> items, Instant collectedAt);

    /** 매출일의 {@code currency} 거래가 가리키는 결제키(중복 없음). */
    Set<String> findPaymentKeysBySoldDate(LocalDate soldDate, CurrencyCode currency);

    /** 결제키가 목록에 있는 거래 전부(매출일 · 통화 무관). 빈 목록이면 질의하지 않는다. */
    List<PgSettlementItem> findByPaymentKeys(Collection<String> paymentKeys);
}
