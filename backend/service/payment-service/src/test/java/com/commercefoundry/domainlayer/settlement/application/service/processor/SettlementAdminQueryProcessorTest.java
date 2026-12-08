package com.commercefoundry.domainlayer.settlement.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.settlement.application.command.SettlementDaySearchCommand;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementMismatchSearchCommand;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.info.SettlementDayAdminInfo;
import com.commercefoundry.domainlayer.settlement.application.info.SettlementMismatchAdminInfo;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchSearchCriteria;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchStatusFilter;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchTypeFilter;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementAdminQueryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.query.SettlementDayAdminQueryResult;
import com.commercefoundry.domainlayer.settlement.application.port.out.query.SettlementMismatchAdminQueryResult;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDayStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchResolution;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchType;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

class SettlementAdminQueryProcessorTest {

    /** 2026-11-25 09:00 KST — 오늘(KST) 2026-11-25, 어제 2026-11-24. */
    private static final Instant NOW = Instant.parse("2026-11-25T00:00:00Z");
    private static final LocalDate YESTERDAY = LocalDate.parse("2026-11-24");
    private static final Instant AT = Instant.parse("2026-11-21T00:00:00Z");

    private final SettlementAdminQueryPort port = mock(SettlementAdminQueryPort.class);
    private final SettlementAdminQueryProcessor processor = new SettlementAdminQueryProcessor(port, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    @DisplayName("요약은 KRW 로 조회하고 칸을 그대로 옮긴다 — 어제까지의 기간은 통과한다")
    void daysAreReadForKrwAndMapped() {
        LocalDate from = YESTERDAY.minusDays(9);
        List<LocalDate> payoutDates = List.of(YESTERDAY.plusDays(1), YESTERDAY.plusDays(2));
        when(port.findDays(from, YESTERDAY, CurrencyCode.KRW)).thenReturn(List.of(new SettlementDayAdminQueryResult(YESTERDAY, SettlementDayStatus.COLLECTED, 3,
            -1_000, 40, -1_040, CurrencyCode.KRW, 2, AT, null, new SettlementDayAdminQueryResult.PayoutSchedule(payoutDates, 1))));

        List<SettlementDayAdminInfo> infos = processor.searchDays(new SettlementDaySearchCommand(from, YESTERDAY));

        assertThat(infos).containsExactly(new SettlementDayAdminInfo(YESTERDAY, SettlementDayStatus.COLLECTED, 3, -1_000, 40, -1_040, CurrencyCode.KRW, 2,
            AT, null, new SettlementDayAdminInfo.PayoutSchedule(payoutDates, 1)));
    }

    @Test
    @DisplayName("요약 기간은 시작 · 끝을 포함해 92일까지 통과하고 93일부터 400(SETTLEMENT_111)이다")
    void maxQueryDaysIs92Inclusive() {
        when(port.findDays(any(), any(), any())).thenReturn(List.of());

        assertThat(processor.searchDays(new SettlementDaySearchCommand(YESTERDAY.minusDays(91), YESTERDAY))).isEmpty();
        assertCode(() -> processor.searchDays(new SettlementDaySearchCommand(YESTERDAY.minusDays(92), YESTERDAY)), SettlementErrorCode.QUERY_PERIOD_INVALID);
    }

    @Test
    @DisplayName("요약 시작일이 끝보다 늦으면 SETTLEMENT_111 이고 저장소를 읽지 않는다 — 하루짜리 기간(시작 = 끝)은 통과한다")
    void startAfterEndIsRejected() {
        assertCode(() -> processor.searchDays(new SettlementDaySearchCommand(YESTERDAY, YESTERDAY.minusDays(1))), SettlementErrorCode.QUERY_PERIOD_INVALID);
        verifyNoInteractions(port);

        when(port.findDays(YESTERDAY, YESTERDAY, CurrencyCode.KRW)).thenReturn(List.of());
        assertThat(processor.searchDays(new SettlementDaySearchCommand(YESTERDAY, YESTERDAY))).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"2026-11-25", "2026-11-26", "2027-01-01"})
    @DisplayName("끝 날짜가 오늘(KST) 이후이면 오늘 포함 SETTLEMENT_112 이다 — 오늘은 PG 자료가 일부라 수집하지 않는다")
    void todayAndFutureAreRejected(LocalDate to) {
        assertCode(() -> processor.searchDays(new SettlementDaySearchCommand(to.minusDays(5), to)), SettlementErrorCode.QUERY_PERIOD_NOT_PAST);
        assertCode(() -> processor.searchMismatches(new SettlementMismatchSearchCommand(null, null, to.minusDays(5), to, 0, 20)),
            SettlementErrorCode.QUERY_PERIOD_NOT_PAST);
        verifyNoInteractions(port);
    }

    @Test
    @DisplayName("오늘 기준은 UTC 가 아니라 KST 날짜다 — UTC 로는 아직 24일인 24일 16:00Z 는 KST 25일 01:00 이라 어제는 24일이다")
    void todayIsKstDate() {
        Instant utcStillTheDayBefore = Instant.parse("2026-11-24T16:00:00Z");
        SettlementAdminQueryProcessor late = new SettlementAdminQueryProcessor(port, Clock.fixed(utcStillTheDayBefore, ZoneOffset.UTC));
        when(port.findDays(any(), any(), any())).thenReturn(List.of());

        assertThat(late.searchDays(new SettlementDaySearchCommand(YESTERDAY, YESTERDAY))).isEmpty();
        assertCode(() -> late.searchDays(new SettlementDaySearchCommand(LocalDate.parse("2026-11-25"), LocalDate.parse("2026-11-25"))),
            SettlementErrorCode.QUERY_PERIOD_NOT_PAST);
    }

    @Test
    @DisplayName("불일치 목록 기간은 시작 · 끝이 함께 있어야 한다 — 하나만 있으면 SETTLEMENT_113 이다")
    void mismatchPeriodMustBeAPair() {
        assertCode(() -> processor.searchMismatches(new SettlementMismatchSearchCommand(null, null, YESTERDAY, null, 0, 20)),
            SettlementErrorCode.QUERY_PERIOD_PAIR_REQUIRED);
        assertCode(() -> processor.searchMismatches(new SettlementMismatchSearchCommand(null, null, null, YESTERDAY, 0, 20)),
            SettlementErrorCode.QUERY_PERIOD_PAIR_REQUIRED);
        verifyNoInteractions(port);
    }

    @Test
    @DisplayName("불일치 목록 기간이 92일을 넘거나 시작이 끝보다 늦으면 SETTLEMENT_111 이다")
    void mismatchPeriodShapeIsChecked() {
        assertCode(() -> processor.searchMismatches(new SettlementMismatchSearchCommand(null, null, YESTERDAY.minusDays(92), YESTERDAY, 0, 20)),
            SettlementErrorCode.QUERY_PERIOD_INVALID);
        assertCode(() -> processor.searchMismatches(new SettlementMismatchSearchCommand(null, null, YESTERDAY, YESTERDAY.minusDays(1), 0, 20)),
            SettlementErrorCode.QUERY_PERIOD_INVALID);
        verifyNoInteractions(port);
    }

    @Test
    @DisplayName("불일치 목록은 필터를 domain 값으로 옮겨 조회하고, 결제키는 앞 8자만 남기고 가려서 Info 로 넘긴다 — 직접 해소 사유는 그대로 옮긴다")
    void mismatchesAreFilteredAndPaymentKeyIsMasked() {
        SettlementMismatchAdminQueryResult row = new SettlementMismatchAdminQueryResult(11L, YESTERDAY, "tgen_abcdefghijklmnop", 9_001L,
            SettlementMismatchType.AMOUNT, SettlementMismatchStatus.RESOLVED, SettlementMismatchResolution.MANUAL, 129_000, 100_000, CurrencyCode.KRW, AT, AT,
            "PG 정산서 확인");
        SettlementMismatchAdminQueryResult ledgerMissing = new SettlementMismatchAdminQueryResult(12L, YESTERDAY, "tgen_short", null,
            SettlementMismatchType.MISSING_IN_LEDGER, SettlementMismatchStatus.OPEN, null, 0, 5_000, CurrencyCode.KRW, AT, null, null);
        PageRequest pageable = PageRequest.of(1, 2);
        when(port.searchMismatches(any())).thenReturn(new PageImpl<>(List.of(row, ledgerMissing), pageable, 5));

        var page = processor.searchMismatches(new SettlementMismatchSearchCommand(SettlementMismatchStatusFilter.RESOLVED, SettlementMismatchTypeFilter.AMOUNT,
            YESTERDAY.minusDays(3), YESTERDAY, 1, 2));

        verify(port).searchMismatches(new SettlementMismatchSearchCriteria(SettlementMismatchStatus.RESOLVED, SettlementMismatchType.AMOUNT,
            YESTERDAY.minusDays(3), YESTERDAY, 1, 2));
        assertThat(page.getTotalElements()).isEqualTo(5);
        assertThat(page.getContent()).containsExactly(
            new SettlementMismatchAdminInfo(11L, YESTERDAY, "tgen_abc***", 9_001L, SettlementMismatchType.AMOUNT, SettlementMismatchStatus.RESOLVED,
                SettlementMismatchResolution.MANUAL, 129_000, 100_000, CurrencyCode.KRW, AT, AT, "PG 정산서 확인"),
            new SettlementMismatchAdminInfo(12L, YESTERDAY, "tgen_sho***", null, SettlementMismatchType.MISSING_IN_LEDGER, SettlementMismatchStatus.OPEN, null,
                0, 5_000, CurrencyCode.KRW, AT, null, null));
        assertThat(page.getContent()).extracting(SettlementMismatchAdminInfo::maskedPaymentKey).doesNotContain("tgen_abcdefghijklmnop", "tgen_short");
    }

    @Test
    @DisplayName("필터와 기간이 모두 없으면 조건 없이 조회한다 — 기간 검증은 건너뛴다")
    void noFiltersMeansNoPeriodCheck() {
        when(port.searchMismatches(any())).thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

        assertThat(processor.searchMismatches(new SettlementMismatchSearchCommand(null, null, null, null, 0, 20)).getContent()).isEmpty();

        verify(port).searchMismatches(new SettlementMismatchSearchCriteria(null, null, null, null, 0, 20));
    }

    private static void assertCode(Runnable call, SettlementErrorCode code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(SettlementException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
    }
}
