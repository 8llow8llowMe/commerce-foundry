package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.Explanation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import java.time.DateTimeException;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.EnumFeature;

/**
 * 탐지 결과 설명 작업 행의 입력 · 결과 JSON(v1)을 쓰고 읽는다. 읽을 때 모르는 칸 · 빠진 칸 · 다른 버전 · 모르는 종류 · 규칙에 어긋난 값은 받지 않는다.
 * 읽지 못한 원문이 예외 메시지에 실리지 않게 실패는 {@link Optional#empty()} 로만 알린다.
 */
@Component
@RequiredArgsConstructor
public class AssistantFindingExplanationStorageProcessor {

    private static final int VERSION = 1;

    private final ObjectMapper mapper;

    private record StoredInput(int v, AssistantFindingType type) {
    }

    private record StoredExplanation(int v, Explanation explanation) {
    }

    public String writeInput(AssistantFindingType type) {
        return mapper.writeValueAsString(new StoredInput(VERSION, Objects.requireNonNull(type, "type")));
    }

    public Optional<AssistantFindingType> readInput(String payloadJson) {
        return read(payloadJson, StoredInput.class).filter(stored -> stored.v() == VERSION).map(StoredInput::type);
    }

    public String writeExplanation(Explanation explanation) {
        return mapper.writeValueAsString(new StoredExplanation(VERSION, explanation));
    }

    public Optional<Explanation> readExplanation(String resultJson) {
        return read(resultJson, StoredExplanation.class).filter(stored -> stored.v() == VERSION).map(StoredExplanation::explanation);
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
