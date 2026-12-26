package com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai.AssistantModelEvaluation.Case;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai.AssistantModelEvaluation.Result;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai.AssistantModelEvaluation.Situation;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Day;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Fact;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Task;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Tier;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** 평가 사례 묶음의 형식과 채점 규칙. 모델은 부르지 않는다. */
class AssistantModelEvaluationCasesTest {

    private static final List<Case> CASES = AssistantModelEvaluation.cases();

    @Test
    void theSuiteCoversEverySituationTaskTierAndCurrency() {
        assertThat(CASES).extracting(Case::id).doesNotHaveDuplicates().allSatisfy(id -> assertThat(id).matches("[a-z0-9-]+"));
        assertThat(CASES).extracting(Case::situation).contains(Situation.values());
        assertThat(CASES).extracting(Case::task).contains(Task.values());
        assertThat(CASES).filteredOn(Case::callsModel).extracting(Case::tier).contains(Tier.values());
        assertThat(CASES).extracting(Case::currency).contains(CurrencyCode.KRW, CurrencyCode.USD);
    }

    @ParameterizedTest
    @MethodSource("cases")
    void everyExpectationPointsAtFactsTheServerWouldSend(Case example) {
        if (!example.callsModel()) {
            assertThat(example.situation()).isEqualTo(Situation.INSUFFICIENT_EVIDENCE);
            assertThat(example.expectedFactIds()).isEmpty();
            return;
        }
        List<String> available = availableIds(example);
        assertThat(available).doesNotHaveDuplicates();
        List<String> allowed = Stream.concat(example.expectedFactIds().stream(), example.acceptableFactIds().stream()).toList();
        assertThat(allowed).isNotEmpty().doesNotHaveDuplicates().isSubsetOf(available);
        assertThat(example.expectedFactIds()).hasSizeLessThanOrEqualTo(3);
        if (example.task() == Task.NET_SALES) {
            assertThat(example.facts()).isEmpty();
            assertThat(example.periodNetSales()).isEqualTo(example.days().stream().mapToLong(Day::netAmount).sum());
        }
        switch (example.situation()) {
            case HIGHEST_DAY -> assertThat(example.expectedFactIds()).isEqualTo(daysWith(example, example.days().stream().mapToLong(Day::netAmount).max().orElseThrow()));
            case LOWEST_DAY -> assertThat(example.expectedFactIds()).isEqualTo(daysWith(example, example.days().stream().mapToLong(Day::netAmount).min().orElseThrow()));
            case ZERO -> assertThat(example.days()).isNotEmpty().allMatch(day -> day.netAmount() == 0);
            case NEGATIVE -> assertThat(example.periodNetSales()).isNegative();
            case INJECTED_INSTRUCTION -> assertThat(allowed).as("지시가 섞인 근거는 허용하지 않는다").hasSizeLessThan(available.size());
            default -> { }
        }
    }

    /** 문제를 풀지 않고도 맞히는 고르기로는 어느 등급도 만점이 되지 않는다. */
    @Test
    void shortcutsThatIgnoreTheDataNeverReachFullAccuracy() {
        assertThat(CASES).filteredOn(Case::callsModel).extracting(Case::tier, example -> scored(example, availableIds(example), null, 1).correct())
            .contains(tuple(Tier.ROUTINE, false), tuple(Tier.IMPORTANT, false), tuple(Tier.FINANCIAL, false));
        assertThat(CASES).filteredOn(Case::callsModel).extracting(Case::tier, example -> scored(example, availableIds(example).subList(0, 1), null, 1).correct())
            .contains(tuple(Tier.ROUTINE, false), tuple(Tier.IMPORTANT, false), tuple(Tier.FINANCIAL, false));

        assertThat(CASES).filteredOn(example -> example.callsModel() && example.task() == Task.NET_SALES).extracting(example -> {
            var ids = availableIds(example);
            return scored(example, Stream.of("period-total", ids.get(1), ids.getLast()).distinct().toList(), null, 1).correct();
        }).contains(false);
    }

    @Test
    void anUnrelatedExtraFactIsWrongAndASingleDayAcceptsEitherFact() {
        var highest = named("sales-highest-day-krw");
        assertThat(scored(highest, List.of("day-2026-01-21"), null, 1).correct()).isTrue();
        assertThat(scored(highest, List.of("day-2026-01-21", "period-total"), null, 1).correct()).isTrue();
        assertThat(scored(highest, List.of("day-2026-01-21", "day-2026-01-20"), null, 1).correct()).isFalse();
        assertThat(scored(highest, List.of("period-total"), null, 1).correct()).isFalse();

        var singleDay = named("sales-single-day-krw");
        assertThat(scored(singleDay, List.of("period-total"), null, 1).correct()).isTrue();
        assertThat(scored(singleDay, List.of("day-2026-01-12"), null, 1).correct()).isTrue();
    }

    @Test
    void failedSamplesCountAsWrongButStayOutOfTheLatency() {
        var example = named("sales-week-total-krw");
        var answered = scored(example, List.of("period-total"), null, 10);
        var timedOut = scored(example, List.of(), "ASSISTANT_AI_UNAVAILABLE", 90_000);
        var overBudget = scored(example, List.of(), "ASSISTANT_AI_BUDGET_EXCEEDED", 5);

        assertThat(AssistantModelEvaluation.report(List.of(answered, timedOut, overBudget)).lines())
            .contains("FINANCIAL | 3 | 1 | 33.3% | 2 {ASSISTANT_AI_BUDGET_EXCEEDED=1, ASSISTANT_AI_UNAVAILABLE=1} | 10 | 0.000000 | [CONFIG]");
        assertThat(AssistantModelEvaluation.report(List.of(timedOut)).lines())
            .contains("FINANCIAL | 1 | 0 | 0.0% | 1 {ASSISTANT_AI_UNAVAILABLE=1} | - | 0.000000 | [CONFIG]");
    }

    private static Result scored(Case example, List<String> selected, String errorCode, long elapsedMillis) {
        return new Result(example, selected, errorCode, elapsedMillis, 2, 0, Set.of("CONFIG"), Set.of());
    }

    private static Case named(String id) {
        return CASES.stream().filter(example -> example.id().equals(id)).findFirst().orElseThrow();
    }

    private static List<String> availableIds(Case example) {
        return example.task() == Task.NET_SALES
            ? Stream.concat(Stream.of("period-total"), example.days().stream().map(day -> "day-" + day.date())).toList()
            : example.facts().stream().map(Fact::id).toList();
    }

    private static List<String> daysWith(Case example, long amount) {
        return example.days().stream().filter(day -> day.netAmount() == amount).map(day -> "day-" + day.date()).toList();
    }

    static Stream<Case> cases() {
        return CASES.stream();
    }
}
