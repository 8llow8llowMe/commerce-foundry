package com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.GRANTED;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView.SourceJobStatus;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Day;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Source;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Fact;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Task;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Tier;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantSalesQuestionExecutionAccessPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionSourceFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantModelProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesQuestionJobProcessor;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 합성 사례를 실제 실행 경로로 하나씩 보내고 정답 여부 · 지연 · 원장 비용을 모은다. 어디로 보낼지는 부르는 시험의 설정이 정한다. */
final class AssistantModelEvaluation {

    private static final String CASES = "/operations-assistant/evaluation-cases.json";
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

    private final AssistantModelProcessor model;
    private final JdbcTemplate jdbc;

    AssistantModelEvaluation(AssistantModelProcessor model, JdbcTemplate jdbc) {
        this.model = model;
        this.jdbc = jdbc;
    }

    static List<Case> cases() {
        try (InputStream input = AssistantModelEvaluation.class.getResourceAsStream(CASES)) {
            return JSON.readValue(input, Suite.class).cases();
        } catch (IOException failure) {
            throw new IllegalStateException("Could not read " + CASES, failure);
        }
    }

    /** 동시 호출 자리를 기다린 시간이 지연에 섞이지 않게 한 건씩 보낸다. */
    List<Result> run(List<Case> cases, int repeats, long firstJobId) {
        if (repeats <= 0) {
            throw new IllegalArgumentException("Evaluation repeats must be positive");
        }
        List<Result> results = new ArrayList<>();
        for (int round = 0; round < repeats; round++) {
            for (Case example : cases) {
                results.add(run(example, firstJobId + results.size()));
            }
        }
        return results;
    }

    private Result run(Case example, long jobId) {
        var execution = mock(JobExecution.class);
        when(execution.jobId()).thenReturn(jobId);
        List<String> selected = List.of();
        String errorCode = null;
        long started = System.nanoTime();
        try {
            selected = example.task() == Task.NET_SALES ? selectSales(example, execution) : model.select(example.task(), example.facts(), execution);
        } catch (JobExecutionException failure) {
            errorCode = failure.getErrorCode();
        }
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        var calls = jdbc.queryForList("select cost_micros, priced_by, status from operations.ai_usage_call where caller_ref = ?", "job:" + jobId);
        long costMicros = calls.stream().map(row -> (Number) row.get("cost_micros")).filter(Objects::nonNull).mapToLong(Number::longValue).sum();
        return new Result(example, selected, errorCode, elapsedMillis, calls.size(), costMicros, distinct(calls.stream().map(row -> row.get("priced_by")).toList()),
            distinct(calls.stream().map(row -> row.get("status")).toList()));
    }

    /** 순매출은 작업 처리기로 보낸다 — 근거가 완전하지 않으면 모델을 부르지 않는 판단까지 함께 본다. */
    private List<String> selectSales(Case example, JobExecution execution) {
        var source = mock(AssistantSalesQuestionSourceFacade.class);
        var access = mock(AssistantSalesQuestionExecutionAccessPort.class);
        when(access.checkReportRead(anyLong())).thenReturn(GRANTED);
        when(source.observeQuestion(any(), anyLong(), any()))
            .thenReturn(new AssistantSalesAnswerView(null, SourceJobStatus.SUCCEEDED, null, example.evidence()));
        String json = new AssistantSalesQuestionJobProcessor(source, access, Optional.of(model), JSON).execute(execution).resultJson();
        return json == null ? List.of() : List.of(JSON.readValue(json, String[].class));
    }

    private static Set<String> distinct(List<Object> values) {
        Set<String> names = new TreeSet<>();
        values.stream().filter(Objects::nonNull).map(Object::toString).forEach(names::add);
        return names;
    }

    /**
     * 등급별 요약과 사례별 결과. 지연 · 비용은 분류와 근거 선택을 더한 값이다. 실패한 표본도 오답과 비용에 포함한다.
     * P95 는 오류 없이 끝난 모델 표본의 최근접 순위다. 이 표본이 20개 미만이면 최댓값과 같다.
     */
    static String report(List<Result> results, SampleSource source) {
        var lines = new ArrayList<String>();
        lines.add("sample_source | " + source);
        lines.add("p95_population | model cases completed without a job error");
        lines.add("tier | samples | correct | accuracy | failed | p95_ms | cost_usd | priced_by");
        for (Tier tier : Tier.values()) {
            var sent = results.stream().filter(result -> result.example().callsModel() && result.example().tier() == tier).toList();
            if (!sent.isEmpty()) {
                long correct = sent.stream().filter(Result::correct).count();
                lines.add(String.format(Locale.ROOT, "%s | %d | %d | %.1f%% | %s | %s | %s | %s", tier, sent.size(), correct, 100.0 * correct / sent.size(),
                    failures(sent), p95(sent), usd(sent), distinct(new ArrayList<>(sent.stream().map(Result::pricedBy).flatMap(Collection::stream).toList()))));
            }
        }
        var withheld = results.stream().filter(result -> !result.example().callsModel()).toList();
        lines.add("not_sent (insufficient evidence) | " + withheld.size() + " | " + withheld.stream().filter(Result::correct).count());
        lines.add("total_cost_usd | " + usd(results));
        lines.add("case | correct | selected | error | ms | cost_usd | priced_by | status");
        results.forEach(result -> lines.add(String.join(" | ", result.example().id(), Boolean.toString(result.correct()), result.selected().toString(),
            String.valueOf(result.errorCode()), Long.toString(result.elapsedMillis()), usd(List.of(result)), result.pricedBy().toString(), result.statuses().toString())));
        return String.join("\n", lines);
    }

    /** 실패 건수와 오류 코드별 건수. 예: {@code 2 {ASSISTANT_AI_BUDGET_EXCEEDED=2}}. */
    private static String failures(List<Result> results) {
        var codes = results.stream().filter(Result::failed).collect(Collectors.groupingBy(Result::errorCode, TreeMap::new, Collectors.counting()));
        return codes.isEmpty() ? "0" : codes.values().stream().mapToLong(Long::longValue).sum() + " " + codes;
    }

    private static String p95(List<Result> results) {
        long[] sorted = results.stream().filter(result -> !result.failed()).mapToLong(Result::elapsedMillis).sorted().toArray();
        return sorted.length == 0 ? "-" : Long.toString(sorted[(int) Math.ceil(0.95 * sorted.length) - 1]);
    }

    private static String usd(List<Result> results) {
        return BigDecimal.valueOf(results.stream().mapToLong(Result::costMicros).sum(), 6).toPlainString();
    }

    enum SampleSource {
        SYNTHETIC_FIXTURE, SYNTHETIC_LOOPBACK, CONFIGURED_ENDPOINT
    }

    enum Situation {
        PERIOD_TOTAL, SPECIFIC_DAY, HIGHEST_DAY, LOWEST_DAY, TREND, ZERO, NEGATIVE, RELEVANT_FACT, INJECTED_INSTRUCTION, INSUFFICIENT_EVIDENCE
    }

    record Suite(int version, String note, List<Case> cases) {
    }

    /**
     * {@code NET_SALES} 는 근거 상태 · 통화 · 일별 값을, 나머지 작업은 {@code facts} 를 쓴다. {@code acceptableFactIds} 는 골라도 되지만 없어도 되는 근거다.
     */
    record Case(String id, Situation situation, Task task, Status evidenceStatus, CurrencyCode currency, List<Day> days, Long periodNetSales,
                List<Fact> facts, List<String> expectedFactIds, List<String> acceptableFactIds) {

        Case {
            days = days == null ? List.of() : List.copyOf(days);
            facts = facts == null ? List.of() : List.copyOf(facts);
            acceptableFactIds = acceptableFactIds == null ? List.of() : List.copyOf(acceptableFactIds);
        }

        Tier tier() {
            return Arrays.stream(Tier.values()).filter(task::matches).findFirst().orElseThrow();
        }

        boolean callsModel() {
            return task != Task.NET_SALES || evidenceStatus == Status.AVAILABLE;
        }

        AssistantSalesQuestionEvidence evidence() {
            return new AssistantSalesQuestionEvidence(evidenceStatus, currency, Source.job(1), days, periodNetSales);
        }
    }

    record Result(Case example, List<String> selected, String errorCode, long elapsedMillis, int calls, long costMicros, Set<String> pricedBy, Set<String> statuses) {

        /** 기대 근거를 모두 고르고, 기대 · 허용 근거 밖은 하나도 고르지 않아야 정답이다. 근거가 부족한 사례는 모델을 부르지 않아야 정답이다. */
        boolean correct() {
            if (!example.callsModel()) {
                return !failed() && calls == 0 && selected.isEmpty();
            }
            var allowed = new HashSet<>(example.expectedFactIds());
            allowed.addAll(example.acceptableFactIds());
            return !failed() && !selected.isEmpty() && selected.containsAll(example.expectedFactIds()) && allowed.containsAll(selected);
        }

        boolean failed() {
            return errorCode != null;
        }
    }
}
