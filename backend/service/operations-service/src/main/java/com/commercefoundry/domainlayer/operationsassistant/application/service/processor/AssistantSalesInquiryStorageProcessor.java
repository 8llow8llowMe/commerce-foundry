package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Answer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.EnumFeature;

/**
 * 매출 문장 문의 작업 행의 입력 · 결과 JSON(v1)을 쓰고 읽는다. 읽을 때 모르는 칸 · 빠진 칸 · 다른 버전 · 규칙에 어긋난 값은 받지 않는다.
 * 읽지 못한 원문이 예외 메시지에 실리지 않게 실패는 {@link Optional#empty()} 로만 알린다.
 */
@Component
@RequiredArgsConstructor
public class AssistantSalesInquiryStorageProcessor {

    private static final int VERSION = 1;

    private final ObjectMapper mapper;

    /**
     * 작업 입력.
     *
     * @param question 정규화하고 개인정보 마스커가 바꾸지 않는 것을 확인한 문장
     * @param askedOn 접수한 날 (매장 시간대) — 재시도가 자정을 넘겨도 상대 기간이 바뀌지 않게 저장한다
     */
    public record Input(String question, LocalDate askedOn, ZoneId zone) {

        public Input {
            Objects.requireNonNull(question, "question");
            Objects.requireNonNull(askedOn, "askedOn");
            Objects.requireNonNull(zone, "zone");
        }

        /** 질문 문장을 로그에 남기지 않는다. */
        @Override
        public String toString() {
            return "Input[askedOn=" + askedOn + ", zone=" + zone + "]";
        }
    }

    private record StoredInput(int v, String question, LocalDate askedOn, ZoneId zone) {

        /** 질문 문장을 로그에 남기지 않는다. */
        @Override
        public String toString() {
            return "StoredInput[v=" + v + "]";
        }
    }

    private record StoredAnswer(int v, Answer answer) {
    }

    public String writeInput(Input input) {
        return mapper.writeValueAsString(new StoredInput(VERSION, input.question(), input.askedOn(), input.zone()));
    }

    public Optional<Input> readInput(String payloadJson) {
        return read(payloadJson, StoredInput.class).filter(stored -> stored.v() == VERSION)
            .filter(stored -> stored.question() != null && !stored.question().isBlank() && stored.askedOn() != null && stored.zone() != null)
            .map(stored -> new Input(stored.question(), stored.askedOn(), stored.zone()));
    }

    public String writeAnswer(Answer answer) {
        return mapper.writeValueAsString(new StoredAnswer(VERSION, answer));
    }

    public Optional<Answer> readAnswer(String resultJson) {
        return read(resultJson, StoredAnswer.class).filter(stored -> stored.v() == VERSION).map(StoredAnswer::answer);
    }

    private <T> Optional<T> read(String json, Class<T> type) {
        if (json == null) {
            return Optional.empty();
        }
        try {
            // 뒤에 남은 토큰 · 중복 칸은 트리로 읽을 때, 모르는 칸 · 빠진 칸은 타입으로 바꿀 때 거절한다
            var strict = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).with(EnumFeature.FAIL_ON_NUMBERS_FOR_ENUMS);
            return Optional.ofNullable(strict.treeToValue(strict.readTree(json), type));
        } catch (JacksonException | IllegalArgumentException | DateTimeException exception) {
            return Optional.empty();
        }
    }
}
