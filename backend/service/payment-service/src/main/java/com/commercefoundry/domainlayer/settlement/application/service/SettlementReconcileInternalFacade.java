package com.commercefoundry.domainlayer.settlement.application.service;

import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentLedgerProcessor;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentLedgerEntry;
import com.commercefoundry.domainlayer.settlement.adapter.in.internal.dto.response.SettlementReconcileResponse;
import com.commercefoundry.domainlayer.settlement.adapter.in.internal.presenter.SettlementReconcileInternalPresenter;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementReconcileCommand;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementCollectionException;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.info.SettlementReconcileInfo;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementCollectionOutcome;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementReconcileTarget;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementReconcileInternalUseCase;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementCollectProcessor;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementReconcileProcessor;
import com.commercefoundry.domainlayer.settlement.domain.model.PgSettlementItem;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementCalendar;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDay;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementReconciliation;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * PG 매출일 하루의 정산 수집 · 대사 (#219, {@code payment-guide.md} §10). 순서:
 *
 * <ol>
 *   <li>플래그 · 날짜 확인 — 오늘(KST) 이후 · 90일 전보다 앞선 날짜는 거절한다</li>
 *   <li><b>PG 를 부르기 전에</b> 매출일을 잡는다(짧은 트랜잭션 — 실행 아이디 · 리스). 같은 매출일의 다른 실행이 있으면 PG 호출 없이 409 다</li>
 *   <li>PG 수집 — 트랜잭션 밖, 모든 페이지</li>
 *   <li>짧은 트랜잭션으로 거래를 맞추고 매출일을 COLLECTED 로 둔다</li>
 *   <li>대사 트랜잭션 — 매출일 잠금 · 원장 조회 · 판정 · 불일치 기록 · RECONCILED</li>
 * </ol>
 *
 * <p>3~5 가 실패하면 이 실행 아이디로 매출일을 FAILED 로 남기고 원래 예외를 올린다 — 호출자(operations 정기 작업)가 다시 부른다.
 * 다른 실행이 매출일을 넘겨받아 생긴 409({@link SettlementException})는 그 실행의 행이라 FAILED 로 바꾸지 않는다.
 */
@Slf4j
@Service
public class SettlementReconcileInternalFacade implements SettlementReconcileInternalUseCase {

    /** 대사 트랜잭션 상한 — 하루 거래 수천 건의 판정 · 쓰기를 넉넉히 덮는다. */
    private static final int RECONCILE_TIMEOUT_SECONDS = 30;

    private final SettlementCollectProcessor collectProcessor;
    private final SettlementReconcileProcessor reconcileProcessor;
    private final PaymentLedgerProcessor paymentLedgerProcessor;
    private final SettlementReconcileInternalPresenter presenter;
    private final Clock clock;
    /** 한 번 만들어 재사용한다 — 설정을 마친 뒤 바뀌지 않아 호출마다 새로 만들 필요가 없다. */
    private final TransactionTemplate reconcileTransaction;

    public SettlementReconcileInternalFacade(
        SettlementCollectProcessor collectProcessor, SettlementReconcileProcessor reconcileProcessor, PaymentLedgerProcessor paymentLedgerProcessor,
        SettlementReconcileInternalPresenter presenter, PlatformTransactionManager transactionManager, Clock clock
    ) {
        this.collectProcessor = collectProcessor;
        this.reconcileProcessor = reconcileProcessor;
        this.paymentLedgerProcessor = paymentLedgerProcessor;
        this.presenter = presenter;
        this.clock = clock;
        this.reconcileTransaction = new TransactionTemplate(transactionManager);
        this.reconcileTransaction.setTimeout(RECONCILE_TIMEOUT_SECONDS);
    }

    /**
     * Facade 에 트랜잭션을 걸지 않는다(호출자 트랜잭션도 끊는다) — PG 정산 조회는 페이지마다 최대 60초 · 429 백오프까지 걸려 DB 커넥션을 쥔 채 기다리면 안 된다
     * ({@code architecture-guide.md} §3 Facade 예외). 저장 구간은 Processor 의 짧은 트랜잭션, 대사 구간은 payment 원장 조회와 정산 기록이 한 트랜잭션이어야 해
     * 시간 상한이 있는 {@link TransactionTemplate} 으로 묶는다 — 다른 컨텍스트 Processor 는 Facade 가 부르고 받은 domain 만 정산 Processor(MANDATORY)에 넘긴다.
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SettlementReconcileResponse reconcile(SettlementReconcileCommand command) {
        Instant startedAt = clock.instant();
        LocalDate soldDate = command.soldDate();
        collectProcessor.requireReconcilable(soldDate, startedAt);

        SettlementDay claimed = collectProcessor.claim(soldDate, startedAt);
        long runId = claimed.runId();
        try {
            return collectAndReconcile(soldDate, runId, startedAt);
        } catch (SettlementException conflict) {
            throw conflict;
        } catch (SettlementCollectionException failure) {
            log.warn("settlement collection failed. soldDate={}, failure={}", soldDate, failure.getFailure());
            recordFailure(soldDate, runId);
            throw new SettlementException(SettlementErrorCode.PG_COLLECTION_FAILED);
        } catch (QueryTimeoutException | TransactionTimedOutException timeout) {
            log.warn("settlement run timed out. soldDate={}, causeType={}", soldDate, timeout.getClass().getSimpleName());
            recordFailure(soldDate, runId);
            throw new SettlementException(SettlementErrorCode.RECONCILE_TIMEOUT, timeout);
        } catch (RuntimeException failure) {
            log.warn("settlement run failed. soldDate={}, causeType={}", soldDate, failure.getClass().getSimpleName());
            recordFailure(soldDate, runId);
            throw failure;
        }
    }

    private SettlementReconcileResponse collectAndReconcile(LocalDate soldDate, long runId, Instant startedAt) {
        List<PgSettlementItem> items = collectProcessor.fetch(soldDate);
        SettlementCollectionOutcome collected = collectProcessor.recordCollection(soldDate, runId, items, clock.instant());

        LocalDate today = SettlementCalendar.today(startedAt);
        SettlementReconcileInfo info = reconcileTransaction.execute(status -> {
            SettlementReconcileTarget target = reconcileProcessor.prepare(soldDate, runId);
            List<PaymentLedgerEntry> ledger = paymentLedgerProcessor.findForSettlement(target.paymentKeys(), target.approvedFrom(), target.approvedTo(),
                SettlementReconciliation.CURRENCY);
            return reconcileProcessor.reconcile(target, ledger, today, clock.instant());
        });
        return presenter.toResponse(info.withStaleDeletedCount(collected.staleDeletedCount()));
    }

    /** 실패 기록이 실패해도(다른 실행이 매출일을 넘겨받음 등) 원래 실패를 가리지 않는다 — 원인 타입만 남긴다. */
    private void recordFailure(LocalDate soldDate, long runId) {
        try {
            collectProcessor.recordFailure(soldDate, runId);
        } catch (RuntimeException exception) {
            log.warn("settlement failure record skipped. soldDate={}, causeType={}", soldDate, exception.getClass().getSimpleName());
        }
    }
}
