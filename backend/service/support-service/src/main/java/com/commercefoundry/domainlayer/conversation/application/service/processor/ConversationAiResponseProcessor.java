package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationAiFailurePort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiResponse;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 어드민 일별 지표의 AI 응답 실패율 칸 (#472). 원장 사실이라 상담 스냅숏과 독립으로 조회 시점에 읽고 저장하지 않는다. */
@Service
@RequiredArgsConstructor
public class ConversationAiResponseProcessor {

    private final ConversationAiFailurePort source;

    /**
     * 요청 기간 중 {@code now} 의 달력 기준으로 이미 끝난 날만 한 번에 읽는다. 오늘 · 미래는 {@code DAY_OPEN} 이고 원장을 부르지 않는다.
     * 컷오프는 마이크로초로 절사한 {@code now} 다 — 오늘 자정은 마이크로초 경계라 절사해도 읽는 기간의 끝보다 앞서지 않는다.
     */
    public Map<LocalDate, ConversationAiResponse> read(LocalDate from, LocalDate to, ZonedDateTime now) {
        LocalDate today = now.toLocalDate();
        LocalDate closedUntil = to.isBefore(today) ? to : today;
        if (!from.isBefore(closedUntil)) {
            return from.datesUntil(to).collect(Collectors.toMap(Function.identity(), date -> ConversationAiResponse.dayOpen()));
        }

        var asOf = now.toInstant().truncatedTo(ChronoUnit.MICROS);
        var observed = source.read(from, closedUntil, asOf);
        return from.datesUntil(to).collect(Collectors.toMap(Function.identity(), date -> {
            if (!date.isBefore(closedUntil)) {
                return ConversationAiResponse.dayOpen();
            }
            return observed.map(days -> ConversationAiResponse.observed(days.get(date), asOf)).orElseGet(ConversationAiResponse::unavailable);
        }));
    }
}
