package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentApprovalOutcomes;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentApprovalOutcomes.CurrencyOutcome;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongPredicate;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 결제 실패 급증 탐지 규칙 (#224, {@link AssistantFindingType#PAYMENT_FAILURE_SPIKE}). 통화별 승인 결과 집계 → 탐지 항목 판정과 알림 내용을 정한다.
 * 원격 호출 · 저장은 하지 않는다 — 원천 조회는 {@link PaymentApprovalOutcomeSourceProcessor}, 수신자(notification)는 스캔 Facade, 저장은 {@link AssistantFindingStateProcessor} 다.
 *
 * <p>통화마다 따로 판정한다 — 원화(국내 카드)와 달러(해외 PayPal)는 다른 계약이라 합치면 한쪽 장애가 다른 쪽 거래량에 묻힌다. 원천 아이디는 통화마다 고정 값이라
 * 결과 행이 통화마다 하나이고, 급증이 끝나면 닫히고 다시 급증하면 같은 행이 새 회차로 열려 다시 알린다.
 * 이미 열린 통화는 여는 기준의 절반까지 유지한다 — 기준 근처에서 오르내릴 때마다 닫혔다 열리며 되풀이해 알리지 않게.
 * 집계는 쪽이 없는 한 번의 조회라 언제나 완전 스캔이다. 알림에는 통화 · 창 길이 · 기준 · 고정 화면 경로만 둔다 — 결제 · 주문 · 회원 · 금액 · PG 메시지를 넣지 않고,
 * 이 클래스는 로그를 남기지 않는다.
 */
@Component
@RequiredArgsConstructor
public class PaymentFailureSpikeFindingProcessor {

    /** 알림 출처 종류(32자 상한). */
    public static final String SOURCE_TYPE = "ASSISTANT_PAYMENT_FAILURE_SPIKE";
    /** 알림과 목록 행이 여는 화면 — 결제 목록의 결제 실패 필터. 화면 권한은 이 종류의 조회 권한과 같은 SETTLEMENT_READ 다. */
    public static final String LINK_PATH = "/admin/payments?status=FAILED";
    /** 원천(payment)을 읽지 못한 스캔의 사유 코드. 원격 본문 · 예외 원문을 사유로 남기지 않는다. */
    public static final String SOURCE_UNAVAILABLE = "SOURCE_UNAVAILABLE";
    /** 창 끝을 관측 시각보다 앞당기는 양. 원천은 컷오프가 원천 서버의 현재 시각을 넘으면 400 으로 거절하므로 인스턴스 간 시계 차를 흡수한다. */
    public static final Duration SOURCE_CUTOFF_MARGIN = Duration.ofMinutes(1);
    /**
     * 관측(저장 경계)의 조회 창 길이. 집계 창({@code window}, 기본 1시간)과 일부러 나눈다 — 저장 경계는 기준 시각(마지막 실패)이 관측 창보다 이른 OPEN 을 EXPIRED 로 닫는데,
     * 집계 창을 그대로 쓰면 실패가 멎은 급증의 마지막 실패가 곧 창 밖으로 빠져 "해소" 가 아니라 "만료" 로 남는다. 이번 집계에 기준 이상으로 나오지 않은 통화는
     * 급증이 끝난 것이므로 RESOLVED 여야 한다. 31일보다 오래 스캔이 멈춰 있던 결과만 만료로 닫힌다.
     */
    static final Duration OBSERVATION_LOOKBACK = Duration.ofDays(31);

    static final int STAGE = 1;

    private static final AssistantFindingType TYPE = AssistantFindingType.PAYMENT_FAILURE_SPIKE;
    private static final AssistantFinding.Severity SEVERITY = AssistantFinding.Severity.WARNING;

    private final AssistantFindingProperties properties;
    private final Clock clock;

    /** 지금(원천을 읽기 시작하는 로컬 시각) 시작하는 집계. 창은 승인 요청 시작 시각 {@code [지금 − 창 길이, 지금 − 1분)}. */
    public Reading startReading() {
        var observedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        return new Reading(observedAt, observedAt.minus(properties.paymentFailureSpike().window()), observedAt.minus(SOURCE_CUTOFF_MARGIN));
    }

    /**
     * 통화마다 판정해 완전 스캔 결과로 만든다. 여는 기준(실패 주문 수 하한 · 실패율 하한)에 이른 통화와, 이미 열려 있고 유지 기준(두 하한의 절반)에 이른 통화가 항목이다.
     * 유지 중인 통화도 같은 단계의 일반 항목이라 저장 경계가 새 알림을 만들지 않는다.
     *
     * @param openSourceIds 이 종류에서 지금 OPEN 인 원천 아이디
     */
    public AssistantFindingObservation observation(Reading reading, PaymentApprovalOutcomes outcomes, Set<Long> openSourceIds) {
        Objects.requireNonNull(reading, "reading");
        Objects.requireNonNull(outcomes, "outcomes");
        Objects.requireNonNull(openSourceIds, "openSourceIds");
        var items = outcomes.currencies().stream()
            .filter(outcome -> spiking(outcome) || (openSourceIds.contains(sourceId(outcome.currency())) && holding(outcome)))
            .map(outcome -> new AssistantFindingObservation.Item(sourceId(outcome.currency()), outcome.lastFailedAttemptAt(), STAGE, SEVERITY))
            .toList();
        return AssistantFindingObservation.complete(TYPE, reading.observedAt(), reading.observedAt().minus(OBSERVATION_LOOKBACK), reading.cutoffExclusive(), items);
    }

    /**
     * 반영 결과로 보낼 알림({@link AssistantFindingAlert#plan} — 종류 공통 규칙). 새 알림은 알림 대기 통화를, 재알림은 이번 관측의 통화를 적는다 —
     * 완전 스캔이라 반영 뒤 남은 OPEN 은 이번 관측의 항목과 같다. 재알림 통화는 유지 기준으로만 남아 있을 수 있어 "기준 이상" 이라고 쓰지 않는다.
     * 열릴 때 수신자를 읽지 못해 미뤄진 새 알림도 그 사이 여는 기준 아래로 내려갔으면 재알림과 같은 문구다.
     */
    public Optional<AssistantFindingAlert> alert(AssistantFindingRecordResult result, AssistantFindingObservation observation, PaymentApprovalOutcomes outcomes) {
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(observation, "observation");
        Objects.requireNonNull(outcomes, "outcomes");
        var settings = properties.paymentFailureSpike();
        var window = RepeatedCancellationFindingProcessor.windowText(settings.window());
        var spiking = outcomes.currencies().stream().filter(this::spiking).map(outcome -> sourceId(outcome.currency())).collect(Collectors.toSet());
        return AssistantFindingAlert.plan(result, settings.reminderInterval(), clock.instant(), SEVERITY,
            pending -> {
                var names = currencyNames(id -> pending.stream().anyMatch(finding -> finding.sourceId() == id));
                return pending.stream().allMatch(finding -> spiking.contains(finding.sourceId()))
                    ? "최근 %s 동안 %s 결제의 승인 실패가 기준(실패 주문 %d건 · 실패율 %d%%) 이상입니다. 결제 목록을 확인해 주세요."
                        .formatted(window, names, settings.minFailedOrders(), settings.minFailureRatePercent())
                    : notSettledTitle(window, names);
            },
            open -> notSettledTitle(window, currencyNames(id -> observation.items().stream().anyMatch(item -> item.sourceId() == id))),
            LINK_PATH, SOURCE_TYPE);
    }

    private static String notSettledTitle(String window, String currencyNames) {
        return "최근 %s 동안 %s 결제의 승인 실패가 아직 가라앉지 않았습니다. 결제 목록을 확인해 주세요.".formatted(window, currencyNames);
    }

    /** 여는 기준 — 실패 주문 수와 실패율이 모두 하한 이상이다. */
    private boolean spiking(CurrencyOutcome outcome) {
        var settings = properties.paymentFailureSpike();
        return outcome.failedOrderCount() >= settings.minFailedOrders() && rateAtLeast(outcome, settings.minFailureRatePercent(), 100);
    }

    /** 유지 기준 — 두 하한의 절반(건수는 올림) 이상이다. 하나라도 절반 아래면 닫는다. 설정이 아니라 고정 규칙이다. */
    private boolean holding(CurrencyOutcome outcome) {
        var settings = properties.paymentFailureSpike();
        return outcome.failedOrderCount() >= (settings.minFailedOrders() + 1) / 2 && rateAtLeast(outcome, settings.minFailureRatePercent(), 200);
    }

    /** 실패 ÷ (실패 + 승인) ≥ numerator ÷ denominator. 정수로만 비교한다 — 건수가 long 전체 범위라 곱셈이 넘칠 수 있어 {@link BigInteger} 를 쓴다. */
    private static boolean rateAtLeast(CurrencyOutcome outcome, int numerator, int denominator) {
        var failed = BigInteger.valueOf(outcome.failedOrderCount());
        var total = failed.add(BigInteger.valueOf(outcome.approvedOrderCount()));
        return failed.multiply(BigInteger.valueOf(denominator)).compareTo(total.multiply(BigInteger.valueOf(numerator))) >= 0;
    }

    /** 통화의 고정 원천 아이디. 저장된 결과와 이어지므로 바꾸지 않는다. 통화가 늘면 여기서 새 값을 정해야 컴파일된다. */
    static long sourceId(CurrencyCode currency) {
        return switch (currency) {
            case KRW -> 1L;
            case USD -> 2L;
        };
    }

    private static String currencyNames(LongPredicate included) {
        return Arrays.stream(CurrencyCode.values()).filter(currency -> included.test(sourceId(currency)))
            .map(PaymentFailureSpikeFindingProcessor::currencyName).collect(Collectors.joining(" · "));
    }

    private static String currencyName(CurrencyCode currency) {
        return switch (currency) {
            case KRW -> "원화";
            case USD -> "달러";
        };
    }

    /**
     * 집계 한 번의 시각.
     *
     * @param observedAt 원천을 읽기 시작한 로컬 시각(마이크로초)
     * @param fromInclusive 집계 창 시작(관측 − 창 길이)
     * @param cutoffExclusive 집계 창 끝(관측 − 1분)
     */
    public record Reading(Instant observedAt, Instant fromInclusive, Instant cutoffExclusive) {

        public Reading {
            Objects.requireNonNull(observedAt, "observedAt");
            Objects.requireNonNull(fromInclusive, "fromInclusive");
            Objects.requireNonNull(cutoffExclusive, "cutoffExclusive");
        }
    }
}
