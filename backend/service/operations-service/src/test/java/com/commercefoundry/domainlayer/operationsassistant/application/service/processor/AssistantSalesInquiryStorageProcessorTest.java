package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Answer;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.AnswerPeriod;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.CurrencyAnswer;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Evidence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Kind;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.PeriodCode;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Row;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.UnsupportedReason;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesInquiryStorageProcessor.Input;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** 작업 행에 남는 JSON(v1)의 모양과 엄격한 읽기. 저장 모양이 바뀌면 이미 저장된 문의를 읽지 못하므로 원문으로 고정한다. */
class AssistantSalesInquiryStorageProcessorTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    private static final AnswerPeriod PERIOD =
        new AnswerPeriod(PeriodCode.DATE_RANGE, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 2), ZONE, false);
    private static final String INPUT = "{\"v\":1,\"question\":\"어제 매출\",\"askedOn\":\"2026-12-30\",\"zone\":\"Asia/Seoul\"}";
    private static final String NET_SALES = """
        {"v":1,"answer":{"kind":"NET_SALES","unsupportedReason":null,
        "period":{"code":"DATE_RANGE","startDate":"2026-12-01","endDate":"2026-12-02","zone":"Asia/Seoul","clamped":false},
        "evidence":"PARTIAL","requestedCurrency":"USD","missingDates":["2026-12-02"],"truncatedDates":[],
        "currencies":[{"currency":"USD","netSales":-5,"orderCount":1,"rows":[]}]}}""";

    private static final String TOP_PRODUCTS = """
        {"v":1,"answer":{"kind":"TOP_PRODUCTS","unsupportedReason":null,
        "period":{"code":"DATE_RANGE","startDate":"2026-12-01","endDate":"2026-12-02","zone":"Asia/Seoul","clamped":false},
        "evidence":"AVAILABLE","requestedCurrency":null,"missingDates":[],"truncatedDates":[],
        "currencies":[{"currency":"KRW","netSales":null,"orderCount":null,
        "rows":[{"rank":1,"name":"합성 ‘저고리’ \\"A\\"","quantity":2,"amount":9007199254740993}]}]}}""";
    private static final String UNSUPPORTED = """
        {"v":1,"answer":{"kind":"UNSUPPORTED","unsupportedReason":"PERIOD_TOO_LONG",
        "period":{"code":"DATE_RANGE","startDate":"2026-12-01","endDate":"2026-12-02","zone":"Asia/Seoul","clamped":false},
        "evidence":"NOT_APPLICABLE","requestedCurrency":null,"missingDates":[],"truncatedDates":[],"currencies":[]}}""";

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final AssistantSalesInquiryStorageProcessor storage = new AssistantSalesInquiryStorageProcessor(mapper);

    @Test
    @DisplayName("입력은 버전 · 문장 · 접수일 · 시간대 네 칸이고 다시 읽으면 같다. 문장은 toString 에 나오지 않는다")
    void roundTripsTheInput() {
        var input = new Input("어제 매출", LocalDate.of(2026, 12, 30), ZONE);

        assertThat(mapper.readTree(storage.writeInput(input))).isEqualTo(mapper.readTree(INPUT));
        assertThat(storage.readInput(storage.writeInput(input))).contains(input);
        assertThat(input.toString()).doesNotContain("어제 매출");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", "null", "[]", "{}", "{\"v\":1", INPUT + "{}",
        "{\"v\":2,\"question\":\"어제 매출\",\"askedOn\":\"2026-12-30\",\"zone\":\"Asia/Seoul\"}",
        "{\"question\":\"어제 매출\",\"askedOn\":\"2026-12-30\",\"zone\":\"Asia/Seoul\"}",
        "{\"v\":1,\"question\":\"어제 매출\",\"askedOn\":\"2026-12-30\"}",
        "{\"v\":1,\"question\":null,\"askedOn\":\"2026-12-30\",\"zone\":\"Asia/Seoul\"}",
        "{\"v\":1,\"question\":\" \",\"askedOn\":\"2026-12-30\",\"zone\":\"Asia/Seoul\"}",
        "{\"v\":1,\"question\":\"어제 매출\",\"askedOn\":\"2026-02-30\",\"zone\":\"Asia/Seoul\"}",
        "{\"v\":1,\"question\":\"어제 매출\",\"askedOn\":\"2026-12-30\",\"zone\":\"Nowhere/City\"}",
        "{\"v\":1,\"question\":\"어제 매출\",\"askedOn\":\"2026-12-30\",\"zone\":\"Asia/Seoul\",\"extra\":1}",
        "{\"v\":1,\"v\":1,\"question\":\"어제 매출\",\"askedOn\":\"2026-12-30\",\"zone\":\"Asia/Seoul\"}"
    })
    @DisplayName("모르는 칸 · 빠진 칸 · 다른 버전 · 중복 칸이 있는 입력은 읽지 않는다")
    void rejectsMalformedInputs(String payload) {
        assertThat(storage.readInput(payload)).isEmpty();
    }

    @Test
    @DisplayName("답은 구조값만 저장하고 문구는 저장하지 않는다. 세 종류 모두 다시 읽으면 같다")
    void roundTripsAnswers() {
        var netSales = new Answer(Kind.NET_SALES, null, PERIOD, Evidence.PARTIAL, CurrencyCode.USD, List.of(LocalDate.of(2026, 12, 2)), List.of(),
            List.of(new CurrencyAnswer(CurrencyCode.USD, -5L, 1L, List.of())));
        var products = new Answer(Kind.TOP_PRODUCTS, null, PERIOD, Evidence.AVAILABLE, null, List.of(), List.of(),
            List.of(new CurrencyAnswer(CurrencyCode.KRW, null, null, List.of(new Row(1, "합성 ‘저고리’ \"A\"", 2, 9_007_199_254_740_993L)))));
        var unsupported = Answer.unsupported(UnsupportedReason.PERIOD_TOO_LONG, PERIOD);

        assertThat(mapper.readTree(storage.writeAnswer(netSales))).isEqualTo(mapper.readTree(NET_SALES));
        assertThat(mapper.readTree(storage.writeAnswer(products))).isEqualTo(mapper.readTree(TOP_PRODUCTS));
        assertThat(mapper.readTree(storage.writeAnswer(unsupported))).isEqualTo(mapper.readTree(UNSUPPORTED));
        for (Answer answer : List.of(netSales, products, unsupported)) {
            assertThat(storage.readAnswer(storage.writeAnswer(answer))).contains(answer);
        }
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "\"v\":1 | \"v\":2",
        "\"clamped\":false | \"clamped\":false,\"text\":\"꾸민 답\"",
        "\"netSales\":-5, | ``",
        "\"netSales\":-5 | \"netSales\":null",
        "\"kind\":\"NET_SALES\" | \"kind\":\"REFUND\"",
        "\"kind\":\"NET_SALES\" | \"kind\":0",
        "\"kind\":\"NET_SALES\" | \"kind\":\"TOP_PRODUCTS\"",
        "\"evidence\":\"PARTIAL\" | \"evidence\":\"AVAILABLE\"",
        "\"unsupportedReason\":null | \"unsupportedReason\":\"CHANNEL\"",
        "\"endDate\":\"2026-12-02\" | \"endDate\":\"2026-11-30\"",
        "\"answer\":{ | \"answer\":null,\"other\":{"
    })
    @DisplayName("모르는 칸 · 빠진 칸 · 모르는 값 · 서로 맞지 않는 칸이 있는 결과는 읽지 않는다")
    void rejectsMalformedAnswers(String original, String replacement) {
        assertThat(storage.readAnswer(NET_SALES)).isPresent();
        assertThat(NET_SALES).contains(original);

        assertThat(storage.readAnswer(NET_SALES.replace(original, replacement))).isEmpty();
    }

    @Test
    @DisplayName("결과가 없거나 다른 작업의 결과면 비어 있다")
    void readsNothingFromOtherResults() {
        assertThat(storage.readAnswer(null)).isEmpty();
        assertThat(storage.readAnswer("[\"period-total\"]")).isEmpty();
        assertThat(storage.readAnswer("{\"reportId\":\"1\"}")).isEmpty();
    }
}
