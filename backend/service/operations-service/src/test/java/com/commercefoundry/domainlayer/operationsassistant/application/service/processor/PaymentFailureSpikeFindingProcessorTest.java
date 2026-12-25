package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.PAYMENT_FAILURE_SPIKE;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentApprovalOutcomes;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentApprovalOutcomes.CurrencyOutcome;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * 결제 실패 급증 탐지 규칙 (#224) — 집계 창과 저장 경계 창, 건수 · 비율 경계(정수 계산), 통화별 독립, 통화 고정 원천 아이디,
 * 알림 내용(통화 · 기간 · 기준만) · 재알림 간격.
 */
class PaymentFailureSpikeFindingProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00.123456789Z");
    private static final Instant OBSERVED = Instant.parse("2026-12-17T03:00:00.123456Z");
    private static final Instant LAST_FAILED = OBSERVED.minus(Duration.ofMinutes(5));

    private static PaymentFailureSpikeFindingProcessor processor(Duration window, Integer minFailed, Integer minRate, Duration reminder) {
        var properties = new AssistantFindingProperties(null, null, null, null, null, null, null,
            new AssistantFindingProperties.PaymentFailureSpike(true, window, minFailed, minRate, reminder));
        return new PaymentFailureSpikeFindingProcessor(properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static PaymentFailureSpikeFindingProcessor defaults() {
        return processor(null, null, null, null);
    }

    private static CurrencyOutcome outcome(CurrencyCode currency, long failed, long approved) {
        return new CurrencyOutcome(currency, failed, approved, failed == 0 ? null : LAST_FAILED);
    }

    private static AssistantFindingObservation observe(PaymentFailureSpikeFindingProcessor processor, CurrencyOutcome... outcomes) {
        return observeOpen(processor, Set.of(), outcomes);
    }

    private static AssistantFindingObservation observeOpen(PaymentFailureSpikeFindingProcessor processor, Set<Long> open, CurrencyOutcome... outcomes) {
        return processor.observation(processor.startReading(), outcomes(outcomes), open);
    }

    private static PaymentApprovalOutcomes outcomes(CurrencyOutcome... outcomes) {
        return new PaymentApprovalOutcomes(List.of(outcomes));
    }

    private static AssistantFinding pending(long sourceId) {
        var item = new AssistantFindingObservation.Item(sourceId, LAST_FAILED, 1, AssistantFinding.Severity.WARNING);
        return AssistantFinding.open(100 + sourceId, PAYMENT_FAILURE_SPIKE, item, NOW);
    }

    private static AssistantFindingRecordResult result(int openCount, Instant lastAlertAt, AssistantFinding... pending) {
        var scan = new AssistantFindingScan(PAYMENT_FAILURE_SPIKE, OBSERVED, OBSERVED, null, lastAlertAt, 1L);
        return new AssistantFindingRecordResult(null, scan, pending.length, 0, 0, 0, 0, openCount, List.of(pending));
    }

    @Test
    void theAggregateWindowIsTheLastHourAndTheObservationWindowIsThirtyOneDays() {
        var reading = defaults().startReading();

        assertThat(reading.observedAt()).as("원천 · 저장 정밀도(마이크로초)로 자른다").isEqualTo(OBSERVED);
        assertThat(reading.fromInclusive()).isEqualTo(OBSERVED.minus(Duration.ofHours(1)));
        assertThat(reading.cutoffExclusive()).isEqualTo(OBSERVED.minus(Duration.ofMinutes(1)));
        assertThat(processor(Duration.ofMinutes(15), null, null, null).startReading().fromInclusive()).isEqualTo(OBSERVED.minus(Duration.ofMinutes(15)));

        // 저장 경계의 창은 집계 창과 나눈다 — 실패가 멎은 급증이 만료(EXPIRED)가 아니라 해소(RESOLVED)로 닫히게.
        var observation = observe(defaults());
        assertThat(observation.type()).isEqualTo(PAYMENT_FAILURE_SPIKE);
        assertThat(observation.windowStart()).isEqualTo(OBSERVED.minus(Duration.ofDays(31)));
        assertThat(observation.windowEnd()).isEqualTo(reading.cutoffExclusive());
        assertThat(observation.complete()).isTrue();
        assertThat(observation.items()).isEmpty();
    }

    @ParameterizedTest(name = "실패 {0} · 승인 {1} → {2}")
    @CsvSource({
        // 건수 하한(10) — 비율이 100% 여도 9건이면 탐지하지 않는다
        "9, 0, false", "10, 0, true",
        // 비율 하한(50%) — 딱 50% 는 탐지, 한 건만 더 승인돼도 아니다
        "10, 10, true", "10, 11, false", "11, 10, true", "9, 9, false",
        // 승인만 있음 · 실패가 많아도 승인이 훨씬 많음
        "0, 500, false", "100, 101, false",
        // long 전체 범위 — 곱셈이 넘치지 않는다
        "9223372036854775807, 9223372036854775807, true", "9223372036854775806, 9223372036854775807, false"
    })
    void aCurrencySpikesOnlyWhenBothTheCountAndTheRateReachTheMinimum(long failed, long approved, boolean spiking) {
        assertThat(observe(defaults(), outcome(KRW, failed, approved)).items()).hasSize(spiking ? 1 : 0);
    }

    @ParameterizedTest(name = "실패율 하한 {0}% · 실패 {1} · 승인 {2} → {3}")
    @CsvSource({"33, 33, 67, true", "34, 33, 67, false", "33, 2, 4, true", "34, 2, 4, false", "1, 2, 198, true", "1, 2, 199, false", "100, 2, 0, true", "100, 200, 1, false"})
    void theRateIsComparedWithoutRounding(int minRate, long failed, long approved, boolean spiking) {
        assertThat(observe(processor(null, 2, minRate, null), outcome(KRW, failed, approved)).items()).hasSize(spiking ? 1 : 0);
    }

    /** 열린 통화의 유지 기준 — 건수 · 비율 둘 다 여는 기준의 절반. 닫힌 통화는 같은 값으로 열리지 않는다. */
    @ParameterizedTest(name = "하한 {0}건 · {1}% 에서 열린 통화, 실패 {2} · 승인 {3} → 유지 {4}")
    @CsvSource({
        // 건수: 딱 절반은 유지, 한 건 적으면 닫힘. 홀수 하한은 올림(11 → 6)
        "10, 50, 9, 0, true", "10, 50, 5, 0, true", "10, 50, 4, 0, false", "11, 50, 6, 0, true", "11, 50, 5, 0, false", "2, 50, 1, 0, true",
        // 비율: 50% 의 절반 25% — 딱 25% 는 유지, 승인 한 건만 더 있어도 닫힘
        "10, 50, 10, 30, true", "10, 50, 10, 31, false", "10, 50, 5, 15, true", "10, 50, 5, 16, false",
        // 홀수 비율의 절반은 올리거나 버리지 않는다 — 33% → 16.5%
        "10, 33, 33, 167, true", "10, 33, 33, 168, false", "10, 1, 5, 995, true", "10, 1, 5, 996, false",
        // 승인만 있거나 long 전체 범위
        "10, 50, 0, 5, false", "10, 50, 9223372036854775807, 9223372036854775807, true"
    })
    void anOpenCurrencyIsHeldDownToHalfOfBothMinimums(int minFailed, int minRate, long failed, long approved, boolean held) {
        var processor = processor(null, minFailed, minRate, null);
        var items = observeOpen(processor, Set.of(1L), outcome(KRW, failed, approved)).items();

        assertThat(items).hasSize(held ? 1 : 0);
        // 유지 중인 관측도 처음 열 때와 같은 단계 · 심각도다 — 단계가 오르지 않아 새 알림 대기가 되지 않는다.
        assertThat(items).allSatisfy(item -> assertThat(item).isEqualTo(new AssistantFindingObservation.Item(1L, LAST_FAILED, 1, AssistantFinding.Severity.WARNING)));
    }

    @Test
    void theHoldingThresholdAppliesOnlyToTheCurrencyThatIsOpen() {
        var both = new CurrencyOutcome[] {outcome(KRW, 9, 0), outcome(USD, 9, 0)};

        assertThat(observeOpen(defaults(), Set.of(), both).items()).isEmpty();
        assertThat(observeOpen(defaults(), Set.of(2L), both).items()).extracting(AssistantFindingObservation.Item::sourceId).containsExactly(2L);
        // 열린 통화가 집계에 아예 없으면 유지하지 않는다.
        assertThat(observeOpen(defaults(), Set.of(2L), outcome(KRW, 9, 0)).items()).isEmpty();
    }

    @Test
    void currenciesAreJudgedSeparatelyWithFixedSourceIds() {
        // 합치면 실패 12 / 전체 1012 로 묻힐 달러(해외 PayPal) 장애가 원화 거래량과 무관하게 걸린다.
        assertThat(observe(defaults(), outcome(KRW, 0, 1_000), outcome(USD, 12, 0)).items())
            .containsExactly(new AssistantFindingObservation.Item(2L, LAST_FAILED, 1, AssistantFinding.Severity.WARNING));
        assertThat(observe(defaults(), outcome(KRW, 10, 0), outcome(USD, 9, 0)).items())
            .containsExactly(new AssistantFindingObservation.Item(1L, LAST_FAILED, 1, AssistantFinding.Severity.WARNING));
        assertThat(observe(defaults(), outcome(KRW, 10, 0), outcome(USD, 10, 0)).items()).extracting(AssistantFindingObservation.Item::sourceId)
            .containsExactly(1L, 2L);
        // 두 통화 모두 하한 미만이면 합이 하한을 넘어도 걸리지 않는다.
        assertThat(observe(defaults(), outcome(KRW, 9, 0), outcome(USD, 9, 0)).items()).isEmpty();
    }

    @Test
    void sourceIdsAreFixedPerCurrencyAndNeverShared() {
        assertThat(PaymentFailureSpikeFindingProcessor.sourceId(KRW)).isEqualTo(1L);
        assertThat(PaymentFailureSpikeFindingProcessor.sourceId(USD)).isEqualTo(2L);
        assertThat(Arrays.stream(CurrencyCode.values()).map(PaymentFailureSpikeFindingProcessor::sourceId)).doesNotHaveDuplicates().allMatch(id -> id > 0);
    }

    @Test
    void theNewAlertNamesThePendingCurrenciesTheWindowAndTheThresholdsOnly() {
        var outcomes = outcomes(outcome(KRW, 10, 0), outcome(USD, 10, 0));
        var both = observe(defaults(), outcome(KRW, 10, 0), outcome(USD, 10, 0));

        // 원화는 이미 알린 급증이 이어지는 중이고 달러만 새로 열렸다 — 새 알림에는 달러만 적는다.
        var alert = defaults().alert(result(2, null, pending(2)), both, outcomes).orElseThrow();
        assertThat(alert.kind()).isEqualTo(NotificationKind.ANOMALY);
        assertThat(alert.severity()).isEqualTo(NotificationSeverity.WARNING);
        assertThat(alert.title()).isEqualTo("최근 1시간 동안 달러 결제의 승인 실패가 기준(실패 주문 10건 · 실패율 50%) 이상입니다. 결제 목록을 확인해 주세요.");
        assertThat(alert.linkPath()).isEqualTo("/admin/payments?status=FAILED");
        assertThat(alert.sourceType()).isEqualTo("ASSISTANT_PAYMENT_FAILURE_SPIKE").hasSizeLessThanOrEqualTo(32);
        assertThat(alert.alerted()).hasSize(1);

        assertThat(processor(Duration.ofMinutes(90), 3, 20, null).alert(result(2, null, pending(1), pending(2)), both, outcomes).orElseThrow().title())
            .isEqualTo("최근 90분 동안 원화 · 달러 결제의 승인 실패가 기준(실패 주문 3건 · 실패율 20%) 이상입니다. 결제 목록을 확인해 주세요.");
    }

    /** 열릴 때 수신자를 읽지 못해 미뤄진 알림이 유지 구간에서 나가면 "기준 이상" 이라고 쓰지 않는다. */
    @Test
    void aDeferredNewAlertBelowTheOpeningThresholdDoesNotClaimTheThreshold() {
        var held = observeOpen(defaults(), Set.of(1L), outcome(KRW, 9, 0));

        var alert = defaults().alert(result(1, null, pending(1)), held, outcomes(outcome(KRW, 9, 0))).orElseThrow();
        assertThat(alert.title()).isEqualTo("최근 1시간 동안 원화 결제의 승인 실패가 아직 가라앉지 않았습니다. 결제 목록을 확인해 주세요.");
        assertThat(alert.alerted()).hasSize(1);
    }

    @Test
    void theLongestTitleFitsTheNotificationTitle() {
        var processor = processor(Duration.ofMinutes(1_439), 10_000, 100, Duration.ofHours(1));
        var outcomes = outcomes(outcome(KRW, 10_000, 0), outcome(USD, 10_000, 0));
        var observation = processor.observation(processor.startReading(), outcomes, Set.of());

        assertThat(processor.alert(result(2, null, pending(1), pending(2)), observation, outcomes).orElseThrow().title()).hasSizeLessThanOrEqualTo(120);
        assertThat(processor.alert(result(2, null), observation, outcomes).orElseThrow().title()).hasSizeLessThanOrEqualTo(120);
    }

    @Test
    void remindersNameTheCurrenciesStillOpenAndAreOffByDefault() {
        var outcomes = outcomes(outcome(KRW, 9, 0));
        var won = observeOpen(defaults(), Set.of(1L), outcome(KRW, 9, 0));
        assertThat(defaults().alert(result(1, null), won, outcomes)).isEmpty();
        assertThat(defaults().alert(AssistantFindingRecordResult.rejected(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION, null), won, outcomes)).isEmpty();

        var reminding = processor(null, null, null, Duration.ofHours(6));
        var due = reminding.alert(result(1, OBSERVED.minus(Duration.ofHours(6))), won, outcomes).orElseThrow();
        assertThat(due.title()).isEqualTo("최근 1시간 동안 원화 결제의 승인 실패가 아직 가라앉지 않았습니다. 결제 목록을 확인해 주세요.");
        assertThat(due.alerted()).isEmpty();
        assertThat(reminding.alert(result(1, OBSERVED.minus(Duration.ofHours(5))), won, outcomes)).isEmpty();
        assertThat(reminding.alert(result(0, null), observe(defaults()), outcomes())).isEmpty();
    }
}
