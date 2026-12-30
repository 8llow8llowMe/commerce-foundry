package com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai.AssistantModelEvaluation.Case;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai.AssistantModelEvaluation.Result;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai.AssistantModelEvaluation.SampleSource;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai.AssistantModelEvaluation.Situation;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Day;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Fact;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Task;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Tier;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantModelProcessor;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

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

        assertThat(AssistantModelEvaluation.report(List.of(answered, timedOut, overBudget), SampleSource.SYNTHETIC_FIXTURE).lines())
            .contains("FINANCIAL | 3 | 1 | 33.3% | 2 {ASSISTANT_AI_BUDGET_EXCEEDED=1, ASSISTANT_AI_UNAVAILABLE=1} | 10 | 0.000000 | [CONFIG]");
        assertThat(AssistantModelEvaluation.report(List.of(timedOut), SampleSource.SYNTHETIC_FIXTURE).lines())
            .contains("FINANCIAL | 1 | 0 | 0.0% | 1 {ASSISTANT_AI_UNAVAILABLE=1} | - | 0.000000 | [CONFIG]");
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', textBlock = """
        19; FINANCIAL | 20 | 18 | 90.0% | 1 {ASSISTANT_AI_UNAVAILABLE=1} | 19 | 0.000166 | [CONFIG]; 0.000166
        20; FINANCIAL | 21 | 19 | 90.5% | 1 {ASSISTANT_AI_UNAVAILABLE=1} | 19 | 0.000167 | [CONFIG]; 0.000167
        21; FINANCIAL | 22 | 20 | 90.9% | 1 {ASSISTANT_AI_UNAVAILABLE=1} | 20 | 0.000168 | [CONFIG]; 0.000168
        """)
    void nearestRankUsesCompletedSamplesIncludingWrongAnswers(int completed, String expectedTierRow, String expectedTotalCost) {
        var example = named("sales-week-total-krw");
        var timeout = new Result(example, List.of(), "ASSISTANT_AI_UNAVAILABLE", 90_000, 2, 147, Set.of("CONFIG"), Set.of("TIMEOUT"));
        var samples = new ArrayList<Result>();
        samples.add(timeout);
        // 내림차순으로 넣어 지연 정렬을 확인한다. 19ms 표본은 응답했지만 관련 없는 근거를 골랐다.
        var irrelevantFact = "day-" + example.days().getFirst().date();
        for (int elapsed = completed; elapsed > 0; elapsed--) {
            var picked = elapsed == 19 ? List.of(irrelevantFact) : List.of("period-total");
            samples.add(new Result(example, picked, null, elapsed, 2, 1, Set.of("CONFIG"), Set.of("COMPLETED")));
        }

        var report = AssistantModelEvaluation.report(samples, SampleSource.SYNTHETIC_FIXTURE);
        assertThat(report.lines().toList())
            .startsWith("sample_source | SYNTHETIC_FIXTURE", "p95_population | model cases completed without a job error")
            .contains(expectedTierRow, "total_cost_usd | " + expectedTotalCost);
    }

    @Test
    void configuredEndpointReportUsesItsOwnSourceLabel() {
        assertThat(AssistantModelEvaluation.report(List.of(), SampleSource.CONFIGURED_ENDPOINT))
            .startsWith("sample_source | CONFIGURED_ENDPOINT\n");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void rejectsNonpositiveRepeatsBeforeRunningACase(int repeats) {
        var model = mock(AssistantModelProcessor.class);
        var ledger = mock(JdbcTemplate.class);
        var evaluation = new AssistantModelEvaluation(model, ledger);

        assertThatThrownBy(() -> evaluation.run(CASES, repeats, 1)).isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Evaluation repeats must be positive");
        verifyNoInteractions(model, ledger);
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
