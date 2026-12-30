package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.Explanation;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.Sentence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.SentenceCode;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenCounts;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot.ScanState;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** 작업 행에 남는 JSON(v1)의 모양과 엄격한 읽기. 저장 모양이 바뀌면 이미 저장된 설명을 읽지 못하므로 원문으로 고정한다. */
class AssistantFindingExplanationStorageProcessorTest {

    private static final Instant COUNTED_AT = Instant.parse("2026-12-30T01:00:00.123456Z");
    private static final String SELECTED = """
        {"v":1,"explanation":{"type":"OVERDUE_FULFILLMENT","countedAt":"2026-12-30T01:00:00.123456Z",
        "snapshot":{"counts":{"info":0,"warning":11,"critical":1},"scanState":"INCOMPLETE","lastCompleteScanAt":"2026-12-30T00:50:00.654321Z"},
        "sentences":[{"code":"COUNT","text":"건수 문장"},{"code":"RULE","text":"기준 문장"},{"code":"NEXT","text":"다음 문장"},{"code":"UNIT","text":"단위 문장"}]}}""";
    private static final String EMPTY = """
        {"v":1,"explanation":{"type":"PAYMENT_FAILURE_SPIKE","countedAt":"2026-12-30T01:00:00.123456Z",
        "snapshot":{"counts":{"info":0,"warning":0,"critical":0},"scanState":"NEVER_COMPLETED","lastCompleteScanAt":null},
        "sentences":[{"code":"COUNT","text":"건수 문장"},{"code":"RULE","text":"기준 문장"}]}}""";

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final AssistantFindingExplanationStorageProcessor storage = new AssistantFindingExplanationStorageProcessor(mapper);

    @Test
    @DisplayName("입력은 버전과 종류 두 칸이고 다시 읽으면 같다")
    void roundTripsTheInput() {
        assertThat(storage.writeInput(AssistantFindingType.OVERDUE_FULFILLMENT)).isEqualTo("{\"v\":1,\"type\":\"OVERDUE_FULFILLMENT\"}");
        for (AssistantFindingType type : AssistantFindingType.values()) {
            assertThat(storage.readInput(storage.writeInput(type))).contains(type);
        }
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
        "", "null", "[]", "{}", "{\"v\":1", "{\"v\":1,\"type\":\"OVERDUE_FULFILLMENT\"}{}", "{\"v\":2,\"type\":\"OVERDUE_FULFILLMENT\"}",
        "{\"type\":\"OVERDUE_FULFILLMENT\"}", "{\"v\":1}", "{\"v\":1,\"type\":null}", "{\"v\":1,\"type\":\"FUTURE_KIND\"}", "{\"v\":1,\"type\":0}",
        "{\"v\":1,\"type\":\"OVERDUE_FULFILLMENT\",\"extra\":1}", "{\"v\":1,\"v\":1,\"type\":\"OVERDUE_FULFILLMENT\"}"
    })
    @DisplayName("모르는 칸 · 빠진 칸 · 다른 버전 · 중복 칸 · 모르는 종류가 있는 입력은 읽지 않는다")
    void rejectsMalformedInputs(String payload) {
        assertThat(storage.readInput(payload)).isEmpty();
    }

    @Test
    @DisplayName("결과는 건수 · 스캔 상태와 서버가 만든 문장을 담고, 고른 문장이 있을 때와 0건일 때 모두 다시 읽으면 같다")
    void roundTripsExplanations() {
        var selected = new Explanation(AssistantFindingType.OVERDUE_FULFILLMENT, COUNTED_AT,
            new AssistantFindingOpenSnapshot(new AssistantFindingOpenCounts(0, 11, 1), ScanState.INCOMPLETE, Instant.parse("2026-12-30T00:50:00.654321Z")),
            List.of(new Sentence(SentenceCode.COUNT, "건수 문장"), new Sentence(SentenceCode.RULE, "기준 문장"), new Sentence(SentenceCode.NEXT, "다음 문장"),
                new Sentence(SentenceCode.UNIT, "단위 문장")));
        var empty = new Explanation(AssistantFindingType.PAYMENT_FAILURE_SPIKE, COUNTED_AT, AssistantFindingOpenSnapshot.of(new AssistantFindingOpenCounts(0, 0, 0), null),
            List.of(new Sentence(SentenceCode.COUNT, "건수 문장"), new Sentence(SentenceCode.RULE, "기준 문장")));

        assertThat(mapper.readTree(storage.writeExplanation(selected))).isEqualTo(mapper.readTree(SELECTED));
        assertThat(mapper.readTree(storage.writeExplanation(empty))).isEqualTo(mapper.readTree(EMPTY));
        assertThat(storage.readExplanation(SELECTED)).contains(selected);
        assertThat(storage.readExplanation(EMPTY)).contains(empty);
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "\"v\":1 | \"v\":2",
        "\"info\":0 | \"info\":0,\"sourceId\":7",
        "\"info\":0, | ``",
        "\"info\":0 | \"info\":null",
        "\"warning\":11 | \"warning\":-11",
        "\"type\":\"OVERDUE_FULFILLMENT\" | \"type\":\"FUTURE_KIND\"",
        "\"type\":\"OVERDUE_FULFILLMENT\" | \"type\":0",
        "\"countedAt\":\"2026-12-30T01:00:00.123456Z\" | \"countedAt\":\"어제\"",
        "\"countedAt\":\"2026-12-30T01:00:00.123456Z\" | \"countedAt\":null",
        "\"scanState\":\"INCOMPLETE\" | \"scanState\":\"MAX_PAGES\"",
        "\"scanState\":\"INCOMPLETE\" | \"scanState\":\"NEVER_COMPLETED\"",
        "\"scanState\":\"INCOMPLETE\", | ``",
        "\"scanState\":\"INCOMPLETE\" | \"scanState\":\"INCOMPLETE\",\"incompleteReason\":\"MAX_PAGES\"",
        "\"lastCompleteScanAt\":\"2026-12-30T00:50:00.654321Z\" | \"lastCompleteScanAt\":null",
        ",\"lastCompleteScanAt\":\"2026-12-30T00:50:00.654321Z\" | ``",
        "\"snapshot\":{ | \"snapshot\":null,\"other\":{",
        "\"code\":\"UNIT\" | \"code\":\"CAUSE\"",
        "\"code\":\"UNIT\" | \"code\":\"NEXT\"",
        "\"code\":\"UNIT\" | \"code\":\"COUNT\"",
        "\"code\":\"COUNT\" | \"code\":\"ALERT\"",
        "\"text\":\"단위 문장\" | \"text\":\" \"",
        "\"text\":\"단위 문장\" | \"text\":\"단위 문장\",\"confidence\":1",
        "\"warning\":11,\"critical\":1 | \"warning\":0,\"critical\":0",
        "\"explanation\":{ | \"explanation\":null,\"other\":{"
    })
    @DisplayName("모르는 칸 · 빠진 칸 · 모르는 값 · 서로 맞지 않는 칸이 있는 결과는 읽지 않는다")
    void rejectsMalformedExplanations(String original, String replacement) {
        assertThat(SELECTED).contains(original);

        assertThat(storage.readExplanation(SELECTED.replace(original, replacement))).isEmpty();
    }

    @Test
    @DisplayName("끝까지 간 적이 없는 결과도 마지막 완료 시각 칸을 빼지 않고 null 로 둔다")
    void requiresAnExplicitNullForTheMissingCompletion() {
        assertThat(EMPTY).contains(",\"lastCompleteScanAt\":null");

        assertThat(storage.readExplanation(EMPTY.replace(",\"lastCompleteScanAt\":null", ""))).isEmpty();
    }

    @Test
    @DisplayName("고른 문장은 확인할 건이 있으면 1 ~ 3개다 — 하나도 없거나 네 개면 읽지 않는다")
    void requiresOneToThreeSelectedSentences() {
        String two = ",{\"code\":\"NEXT\",\"text\":\"다음 문장\"},{\"code\":\"UNIT\",\"text\":\"단위 문장\"}";
        assertThat(SELECTED).contains(two);

        assertThat(storage.readExplanation(SELECTED.replace(two, ""))).isEmpty();
        assertThat(storage.readExplanation(SELECTED.replace(two, two + ",{\"code\":\"ALERT\",\"text\":\"알림 문장\"}"))).isPresent();
        assertThat(storage.readExplanation(SELECTED.replace(two, two + ",{\"code\":\"ALERT\",\"text\":\"알림 문장\"},{\"code\":\"WINDOW\",\"text\":\"기간 문장\"}")))
            .isEmpty();
    }

    @Test
    @DisplayName("결과가 없거나 다른 작업의 결과면 비어 있다")
    void readsNothingFromOtherResults() {
        assertThat(storage.readExplanation(null)).isEmpty();
        assertThat(storage.readExplanation("[\"period-total\"]")).isEmpty();
        assertThat(storage.readExplanation("{\"v\":1,\"answer\":{}}")).isEmpty();
    }
}
