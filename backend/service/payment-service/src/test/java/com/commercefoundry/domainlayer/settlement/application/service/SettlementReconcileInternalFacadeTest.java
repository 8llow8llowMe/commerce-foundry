package com.commercefoundry.domainlayer.settlement.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentLedgerProcessor;
import com.commercefoundry.domainlayer.settlement.adapter.in.internal.dto.response.SettlementReconcileResponse;
import com.commercefoundry.domainlayer.settlement.adapter.in.internal.presenter.SettlementReconcileInternalPresenter;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementReconcileCommand;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementCollectionException;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.info.SettlementReconcileInfo;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementCollectionOutcome;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementReconcileTarget;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementCollectProcessor;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementReconcileProcessor;
import com.commercefoundry.domainlayer.settlement.domain.model.PgSettlementItem;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementCollectionSummary;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDay;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDayStatus;
import com.commercefoundry.global.properties.PaymentSettlementProperties;
import com.commercefoundry.messaging.support.NoOpTransactionManager;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.TransactionTimedOutException;

class SettlementReconcileInternalFacadeTest {

    /** 2026-11-25 09:00 KST. */
    static final Instant NOW = Instant.parse("2026-11-25T00:00:00Z");
    static final LocalDate SOLD_DATE = LocalDate.parse("2026-11-20");
    static final long RUN_ID = 777L;
    static final SettlementCollectionSummary EMPTY_SUMMARY = new SettlementCollectionSummary(0, 0, 0, 0, CurrencyCode.KRW);
    static final SettlementReconcileCommand COMMAND = new SettlementReconcileCommand(SOLD_DATE);

    final SettlementCollectProcessor collect = mock(SettlementCollectProcessor.class);
    final SettlementReconcileProcessor reconcile = mock(SettlementReconcileProcessor.class);
    final PaymentLedgerProcessor ledger = mock(PaymentLedgerProcessor.class);
    final SettlementReconcileInternalFacade facade = new SettlementReconcileInternalFacade(collect, reconcile, ledger,
        new SettlementReconcileInternalPresenter(), new NoOpTransactionManager(), Clock.fixed(NOW, ZoneOffset.UTC));

    final SettlementDay claimed = SettlementDay.claimed(1L, SOLD_DATE, CurrencyCode.KRW, RUN_ID, NOW);
    final SettlementDay collected = claimed.collected(RUN_ID, EMPTY_SUMMARY, NOW);
    final SettlementReconcileTarget target = new SettlementReconcileTarget(collected, Set.of("tgen_facade_0001"), Instant.parse("2026-11-19T15:00:00Z"),
        Instant.parse("2026-11-20T15:00:00Z"));

    @Test
    @DisplayName("매출일 잡기 → PG 수집 → 저장 → 대사 순서로 잇고, 대사 트랜잭션 안에서 payment 원장을 KST 하루 범위 · KRW 로 읽는다")
    void orchestratesInOrderAndClaimsBeforeFetch() {
        List<PgSettlementItem> items = List.of();
        stubHappyPath(items);

        SettlementReconcileResponse response = facade.reconcile(COMMAND);

        InOrder order = inOrder(collect, reconcile, ledger);
        order.verify(collect).requireReconcilable(SOLD_DATE, NOW);
        order.verify(collect).claim(SOLD_DATE, NOW);
        order.verify(collect).fetch(SOLD_DATE);
        order.verify(collect).recordCollection(eq(SOLD_DATE), eq(RUN_ID), eq(items), any());
        order.verify(reconcile).prepare(SOLD_DATE, RUN_ID);
        order.verify(ledger).findForSettlement(target.paymentKeys(), target.approvedFrom(), target.approvedTo(), CurrencyCode.KRW);
        order.verify(reconcile).reconcile(eq(target), anyList(), eq(LocalDate.parse("2026-11-25")), any());
        verify(collect, never()).recordFailure(any(), anyLong());
        assertThat(response.pgAmountTotal().amount()).isEqualTo(-1_000);
        assertThat(response.pgAmountTotal().currency()).isEqualTo("KRW");
        assertThat(response.status().code()).isEqualTo("RECONCILED");
        assertThat(response.staleDeletedCount()).isEqualTo(2);
        assertThat(response.approvalUncollectedCount()).isEqualTo(3);
        assertThat(response.netZeroSkippedCount()).isEqualTo(4);
    }

    @Test
    @DisplayName("같은 매출일을 다른 실행이 잡고 있으면 claim 의 409 로 끝난다 — PG 도 저장도 대사도 부르지 않고 실패 기록도 하지 않는다")
    void claimConflictStopsBeforePg() {
        when(collect.claim(SOLD_DATE, NOW)).thenThrow(new SettlementException(SettlementErrorCode.RECONCILE_CONFLICT));

        assertThatThrownBy(() -> facade.reconcile(COMMAND)).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));
        verify(collect, never()).fetch(any());
        verify(collect, never()).recordCollection(any(), anyLong(), any(), any());
        verify(collect, never()).recordFailure(any(), anyLong());
        verifyNoInteractions(reconcile, ledger);
    }

    @Test
    @DisplayName("PG 수집이 실패하면 이 실행 아이디로 매출일을 FAILED 로 남기고 503 SETTLEMENT_003 — 저장 · 대사는 하지 않는다")
    void collectionFailureRecordsFailedDay() {
        when(collect.claim(SOLD_DATE, NOW)).thenReturn(claimed);
        when(collect.fetch(SOLD_DATE)).thenThrow(new SettlementCollectionException(SettlementCollectionException.Failure.UNAVAILABLE));

        assertThatThrownBy(() -> facade.reconcile(COMMAND)).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.PG_COLLECTION_FAILED));
        verify(collect).recordFailure(SOLD_DATE, RUN_ID);
        verify(collect, never()).recordCollection(any(), anyLong(), any(), any());
        verifyNoInteractions(reconcile, ledger);
    }

    @Test
    @DisplayName("실패 기록마저 실패해도(다른 실행이 넘겨받음) 수집 실패 503 을 가리지 않는다")
    void failureRecordErrorDoesNotMaskCollectionFailure() {
        when(collect.claim(SOLD_DATE, NOW)).thenReturn(claimed);
        when(collect.fetch(SOLD_DATE)).thenThrow(new SettlementCollectionException(SettlementCollectionException.Failure.RATE_LIMITED));
        when(collect.recordFailure(SOLD_DATE, RUN_ID)).thenThrow(new SettlementException(SettlementErrorCode.RECONCILE_CONFLICT));

        assertThatThrownBy(() -> facade.reconcile(COMMAND)).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.PG_COLLECTION_FAILED));
    }

    @Test
    @DisplayName("대사 단계가 계약 위반 · 데이터 오류로 실패하면 이 실행 아이디로 FAILED 를 남기고 원래 예외를 그대로 올린다")
    void reconcileStageFailureRecordsFailedDayAndRethrows() {
        stubHappyPath(List.of());
        IllegalArgumentException failure = new IllegalArgumentException("취소 원장 통화가 결제 통화와 다릅니다");
        when(ledger.findForSettlement(any(), any(), any(), any())).thenThrow(failure);

        assertThatThrownBy(() -> facade.reconcile(COMMAND)).isSameAs(failure);
        verify(collect).recordFailure(SOLD_DATE, RUN_ID);
    }

    @Test
    @DisplayName("저장 단계의 예기치 못한 예외도 FAILED 를 남기고 올린다")
    void collectionStageUnexpectedFailureRecordsFailedDay() {
        when(collect.claim(SOLD_DATE, NOW)).thenReturn(claimed);
        when(collect.fetch(SOLD_DATE)).thenReturn(List.of());
        IllegalStateException failure = new IllegalStateException("저장 실패");
        when(collect.recordCollection(eq(SOLD_DATE), eq(RUN_ID), any(), any())).thenThrow(failure);

        assertThatThrownBy(() -> facade.reconcile(COMMAND)).isSameAs(failure);
        verify(collect).recordFailure(SOLD_DATE, RUN_ID);
        verifyNoInteractions(reconcile, ledger);
    }

    @Test
    @DisplayName("저장 단계의 409(다른 실행이 매출일을 넘겨받음)는 그 실행의 행이라 FAILED 로 바꾸지 않는다")
    void conflictDuringCollectionRecordDoesNotRecordFailure() {
        when(collect.claim(SOLD_DATE, NOW)).thenReturn(claimed);
        when(collect.fetch(SOLD_DATE)).thenReturn(List.of());
        when(collect.recordCollection(eq(SOLD_DATE), eq(RUN_ID), any(), any())).thenThrow(new SettlementException(SettlementErrorCode.RECONCILE_CONFLICT));

        assertThatThrownBy(() -> facade.reconcile(COMMAND)).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));
        verify(collect, never()).recordFailure(any(), anyLong());
        verifyNoInteractions(reconcile, ledger);
    }

    @Test
    @DisplayName("대사 단계의 409(prepare 가 다른 실행의 행을 봄)도 FAILED 로 바꾸지 않는다")
    void conflictDuringPrepareDoesNotRecordFailure() {
        stubHappyPath(List.of());
        when(reconcile.prepare(SOLD_DATE, RUN_ID)).thenThrow(new SettlementException(SettlementErrorCode.RECONCILE_CONFLICT));

        assertThatThrownBy(() -> facade.reconcile(COMMAND)).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));
        verify(collect, never()).recordFailure(any(), anyLong());
        verifyNoInteractions(ledger);
    }

    @Test
    @DisplayName("대사 트랜잭션 시간 초과(쿼리 타임아웃)는 409 가 아니라 503 SETTLEMENT_004 로 내고 FAILED 를 남긴다 — 재시도 대상")
    void queryTimeoutIs503AndRecordsFailure() {
        stubHappyPath(List.of());
        when(ledger.findForSettlement(any(), any(), any(), any())).thenThrow(new QueryTimeoutException("timeout"));

        assertThatThrownBy(() -> facade.reconcile(COMMAND)).isInstanceOfSatisfying(SettlementException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_TIMEOUT);
            assertThat(exception.getErrorCode().getHttpStatus().value()).isEqualTo(503);
        });
        verify(collect).recordFailure(SOLD_DATE, RUN_ID);
    }

    @Test
    @DisplayName("트랜잭션 시간 초과(TransactionTimedOutException)도 503 SETTLEMENT_004 이다")
    void transactionTimeoutIs503() {
        stubHappyPath(List.of());
        when(reconcile.reconcile(any(), anyList(), any(), any())).thenThrow(new TransactionTimedOutException("deadline"));

        assertThatThrownBy(() -> facade.reconcile(COMMAND)).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_TIMEOUT));
        verify(collect).recordFailure(SOLD_DATE, RUN_ID);
    }

    @Test
    @DisplayName("플래그 OFF — PG · DB 전에 409 SETTLEMENT_001")
    void disabledRejectsBeforePg() {
        SettlementCollectProcessor real = collectProcessor(false);
        SettlementReconcileInternalFacade disabled = new SettlementReconcileInternalFacade(real, reconcile, ledger, new SettlementReconcileInternalPresenter(),
            new NoOpTransactionManager(), Clock.fixed(NOW, ZoneOffset.UTC));

        assertThatThrownBy(() -> disabled.reconcile(COMMAND)).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.SETTLEMENT_DISABLED));
        verifyNoInteractions(reconcile, ledger);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-11-26", "2026-11-25", "2026-08-26"})
    @DisplayName("오늘(KST) 이후 · 오늘 · 90일보다 앞선 매출일은 400 SETTLEMENT_102 — 오늘은 PG 자료가 일부라 오탐을 만든다")
    void outOfRangeDateRejected(String soldDate) {
        SettlementCollectProcessor real = collectProcessor(true);

        assertThatThrownBy(() -> real.requireReconcilable(LocalDate.parse(soldDate), NOW)).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.SOLD_DATE_OUT_OF_RANGE));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-11-24", "2026-08-27"})
    @DisplayName("어제(KST) · 정확히 90일 전은 받는다")
    void boundaryDatesAccepted(String soldDate) {
        collectProcessor(true).requireReconcilable(LocalDate.parse(soldDate), NOW);
    }

    private void stubHappyPath(List<PgSettlementItem> items) {
        when(collect.claim(SOLD_DATE, NOW)).thenReturn(claimed);
        when(collect.fetch(SOLD_DATE)).thenReturn(items);
        when(collect.recordCollection(eq(SOLD_DATE), eq(RUN_ID), eq(items), any())).thenReturn(new SettlementCollectionOutcome(collected, 2));
        when(reconcile.prepare(SOLD_DATE, RUN_ID)).thenReturn(target);
        when(ledger.findForSettlement(target.paymentKeys(), target.approvedFrom(), target.approvedTo(), CurrencyCode.KRW)).thenReturn(List.of());
        when(reconcile.reconcile(eq(target), anyList(), eq(LocalDate.parse("2026-11-25")), any())).thenReturn(
            new SettlementReconcileInfo(SOLD_DATE, 0, -1_000, CurrencyCode.KRW, 1, 1, 0, 0, 3, 4, 0, SettlementDayStatus.RECONCILED));
    }

    private static SettlementCollectProcessor collectProcessor(boolean enabled) {
        return new SettlementCollectProcessor(soldDate -> {
            throw new AssertionError("PG 를 부르면 안 된다");
        }, null, null, new SnowflakeIdGenerator(1, 1), new PaymentSettlementProperties(enabled));
    }
}
