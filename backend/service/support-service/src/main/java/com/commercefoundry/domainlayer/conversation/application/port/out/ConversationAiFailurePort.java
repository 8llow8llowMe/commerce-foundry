package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiCallOutcomes;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;

public interface ConversationAiFailurePort {

    /**
     * 서울 호출일 {@code [from, to)} 의 상담 AI 호출 분류 건수를 {@code asOf} 컷오프로 한 번에 읽는다. 요청한 모든 날짜를 담고, 원장 의존성 장애나
     * 응답 계약(시간대 · 기간 · 컷오프 · 날짜 완결 · 음수) 위반이면 비어 있다.
     */
    Optional<Map<LocalDate, ConversationAiCallOutcomes>> read(LocalDate from, LocalDate to, Instant asOf);
}
