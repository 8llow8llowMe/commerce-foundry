package com.commercefoundry.domainlayer.settlement.application.service.processor;

import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementCollectionOutcome;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementDayRepositoryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementGatewayPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementItemRepositoryPort;
import com.commercefoundry.domainlayer.settlement.domain.model.PgSettlementItem;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementCalendar;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementCollectionSummary;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDay;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementReconciliation;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementTransitionException;
import com.commercefoundry.global.properties.PaymentSettlementProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * PG 정산 수집 (#219, {@code payment-guide.md} §10). PG 조회는 트랜잭션 밖이고, 저장 구간만 이 Processor 의 짧은 트랜잭션이다 — Facade 가 순서를 잇는다.
 * 실행 하나는 PG 를 부르기 전에 매출일 행을 잡고({@link #claim} — 실행 아이디 · 리스), 그 뒤의 저장 · 실패 기록은 모두 그 실행 아이디가 맞아야 한다.
 * 같은 매출일의 동시 실행은 잠금(NOWAIT)과 리스로 둘째가 PG 를 부르기 전에 409 다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SettlementCollectProcessor {

    /** 매출일 잡기 · 실패 기록은 행 하나를 읽고 쓰는 일이라 짧게 끊는다. */
    private static final int CLAIM_TIMEOUT_SECONDS = 5;
    private static final int FAILURE_TIMEOUT_SECONDS = 5;
    /** 거래 수천 건 upsert · 사라진 거래 삭제를 넉넉히 덮는 상한. 넘으면 롤백되고 호출자가 다시 부른다. */
    private static final int COLLECTION_TIMEOUT_SECONDS = 30;

    private final SettlementGatewayPort gatewayPort;
    private final SettlementItemRepositoryPort itemPort;
    private final SettlementDayRepositoryPort dayPort;
    private final SnowflakeIdGenerator idGenerator;
    private final PaymentSettlementProperties properties;

    /**
     * DB · PG 전에 본다 — 기능 플래그(기본 OFF), 매출일 범위(오늘(KST) 이후 · 90일 전보다 앞선 날짜 거절. 오늘도 거절한다 — 오늘 PG 자료는 일부라 오탐을 만든다).
     *
     * @throws SettlementException 409 {@code SETTLEMENT_001} 꺼짐 · 400 {@code SETTLEMENT_102} 범위 밖
     */
    public void requireReconcilable(LocalDate soldDate, Instant now) {
        if (!properties.enabled()) {
            throw new SettlementException(SettlementErrorCode.SETTLEMENT_DISABLED);
        }
        if (soldDate == null || !SettlementCalendar.reconcilable(soldDate, SettlementCalendar.today(now))) {
            throw new SettlementException(SettlementErrorCode.SOLD_DATE_OUT_OF_RANGE);
        }
    }

    /**
     * 이 실행이 매출일을 잡는다 — PG 를 부르기 전에 한다. 행이 없으면 새 실행 아이디로 만들고, 있으면 {@link SettlementDay#claim} 으로 넘겨받는다(요약 칸은 그대로).
     * 새 실행 아이디는 Snowflake 다.
     *
     * @return COLLECTING 으로 저장된 매출일 — {@link SettlementDay#runId()} 가 이 실행의 아이디다
     * @throws SettlementException 409 {@code SETTLEMENT_002} — 다른 실행이 리스 안에서 수집 중이거나 행 잠금 · 버전 충돌
     */
    @Transactional(timeout = CLAIM_TIMEOUT_SECONDS)
    public SettlementDay claim(LocalDate soldDate, Instant now) {
        long runId = idGenerator.generateId();
        try {
            SettlementDay day = dayPort.lockBySoldDateAndCurrency(soldDate, SettlementReconciliation.CURRENCY)
                .map(existing -> existing.claim(runId, now, SettlementDay.DEFAULT_CLAIM_LEASE))
                .orElseGet(() -> SettlementDay.claimed(idGenerator.generateId(), soldDate, SettlementReconciliation.CURRENCY, runId, now));
            return dayPort.save(day);
        } catch (SettlementTransitionException exception) {
            throw new SettlementException(SettlementErrorCode.RECONCILE_CONFLICT);
        }
    }

    /**
     * PG 에서 매출일의 정산 거래를 모두 읽는다. 트랜잭션을 걸지 않는다 — 한 페이지에 최대 60초(토스 권고 read timeout)라 DB 커넥션을 쥐고 기다리지 않게.
     *
     * @throws com.commercefoundry.domainlayer.settlement.application.exception.SettlementCollectionException 수집 실패
     */
    public List<PgSettlementItem> fetch(LocalDate soldDate) {
        return gatewayPort.fetchSettlements(soldDate);
    }

    /**
     * 수집 결과를 저장한다 — 매출일 행을 잠가 이 실행의 것인지 확인하고 COLLECTED 로 둔 뒤, 거래를 거래키로 맞춘다(없는 거래키는 지운다 — PG 가 정산 내역에서 뺀 거래).
     * 매출일 행을 먼저 써서 다른 실행과의 충돌이 거래 쓰기 전에 드러나게 한다.
     *
     * @throws SettlementException 409 {@code SETTLEMENT_002} — 그 사이 다른 실행이 매출일을 넘겨받았거나(실행 아이디 불일치) 잠금 · 버전 충돌
     */
    @Transactional(timeout = COLLECTION_TIMEOUT_SECONDS)
    public SettlementCollectionOutcome recordCollection(LocalDate soldDate, long runId, List<PgSettlementItem> items, Instant now) {
        SettlementCollectionSummary summary = SettlementCollectionSummary.of(items, SettlementReconciliation.CURRENCY);
        SettlementDay locked = lockExisting(soldDate);
        SettlementDay saved;
        try {
            saved = dayPort.save(locked.collected(runId, summary, now));
        } catch (SettlementTransitionException exception) {
            throw new SettlementException(SettlementErrorCode.RECONCILE_CONFLICT);
        }
        int staleDeleted = itemPort.replaceSoldDate(soldDate, items, now);
        if (staleDeleted > 0) {
            log.info("settlement collection removed items the PG no longer lists. soldDate={}, count={}", soldDate, staleDeleted);
        }
        return new SettlementCollectionOutcome(saved, staleDeleted);
    }

    /**
     * 이 실행이 수집 · 대사를 마치지 못했음을 남긴다 — 매출일 행을 FAILED 로. 요약 칸은 마지막 성공 값 그대로다.
     *
     * @throws SettlementException 409 {@code SETTLEMENT_002} — 다른 실행이 매출일을 넘겨받았거나 이미 끝났다(실행 아이디 불일치 · 상태 불일치), 잠금 · 버전 충돌
     */
    @Transactional(timeout = FAILURE_TIMEOUT_SECONDS)
    public SettlementDay recordFailure(LocalDate soldDate, long runId) {
        SettlementDay locked = lockExisting(soldDate);
        try {
            return dayPort.save(locked.fail(runId));
        } catch (SettlementTransitionException exception) {
            throw new SettlementException(SettlementErrorCode.RECONCILE_CONFLICT);
        }
    }

    /** 이 실행이 잡은 행이 있어야 한다 — 없으면(지워졌거나 잡은 적 없음) 이 실행의 결과를 둘 곳이 없어 409 다. */
    private SettlementDay lockExisting(LocalDate soldDate) {
        return dayPort.lockBySoldDateAndCurrency(soldDate, SettlementReconciliation.CURRENCY)
            .orElseThrow(() -> new SettlementException(SettlementErrorCode.RECONCILE_CONFLICT));
    }
}
