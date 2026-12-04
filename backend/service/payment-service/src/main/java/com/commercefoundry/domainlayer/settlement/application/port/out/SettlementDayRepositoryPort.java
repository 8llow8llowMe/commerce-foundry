package com.commercefoundry.domainlayer.settlement.application.port.out;

import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDay;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** 매출일 요약 저장소 (#219). 호출자의 트랜잭션 안에서 돈다. 행은 (매출일, 통화)마다 하나다. */
public interface SettlementDayRepositoryPort {

    /**
     * 매출일 · 통화 행을 잠가 읽는다(PostgreSQL {@code for no key update nowait}). 같은 매출일의 수집 · 대사 실행이 줄을 서지 않고 둘째가 바로 409 다.
     *
     * @throws com.commercefoundry.domainlayer.settlement.application.exception.SettlementException 409 {@code SETTLEMENT_002} — 다른 실행이 잡고 있다
     */
    Optional<SettlementDay> lockBySoldDateAndCurrency(LocalDate soldDate, CurrencyCode currency);

    /**
     * 매출일 목록의 {@code currency} 행을 <b>잠그지 않고</b> 읽는다 — 결제별 수수료의 확정 판정(#362)이 대사 완료 여부만 본다. 없는 매출일은 빠진다.
     * IN 절 한 번(목록이 길면 조각마다)이고 빈 목록이면 질의하지 않는다. 순서는 보장하지 않는다.
     */
    List<SettlementDay> findBySoldDates(Collection<LocalDate> soldDates, CurrencyCode currency);

    /**
     * 저장하고 바로 flush 한다. 버전이 null 이면 INSERT, 아니면 버전 확인 UPDATE 다.
     *
     * @throws com.commercefoundry.domainlayer.settlement.application.exception.SettlementException 409 {@code SETTLEMENT_002} — 같은 매출일 · 통화 행을 다른 실행이
     *     먼저 만들었거나 버전 충돌이다
     */
    SettlementDay save(SettlementDay day);
}
