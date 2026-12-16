package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontact;
import com.commercefoundry.global.properties.SupportRecontactMetricsProperties;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 어드민 일별 지표의 재문의율 칸 (#472). 상담 스냅숏(rebuild)은 운영에서 부르는 곳이 없으므로 AI 응답 실패율과 같이 조회 시점에 읽고 저장하지 않는다.
 * 트랜잭션을 걸지 않는다 — 관측이 끝난 날마다 {@link ConversationRecontactObservationProcessor#read} 의 짧은 읽기 트랜잭션을 하나씩 연다.
 */
@Service
@RequiredArgsConstructor
public class ConversationRecontactProcessor {

    private final ConversationRecontactObservationProcessor observation;
    private final SupportRecontactMetricsProperties properties;

    /**
     * 요청 기간의 날짜마다 상태를 정한다. 꺼져 있으면 {@code DISABLED}, 그 날짜의 다음 자정 + N × 24시간이 {@code now} 보다 늦으면 {@code OBSERVING} 이고
     * 둘 다 저장소를 읽지 않는다. 관측이 끝난 날만 [그 날 자정, 다음 자정) 에 첫 종료한 대화를 읽는다. 날짜 경계는 {@code now} 의 시간대를 쓴다.
     * 컷오프는 마이크로초로 절사한 {@code now} 다 — 자정 + N일은 마이크로초 경계라 절사해도 관측 완료 판정이 바뀌지 않는다.
     */
    public Map<LocalDate, ConversationRecontact> read(LocalDate from, LocalDate to, ZonedDateTime now,
                                                      Function<Set<Long>, Map<Long, Instant>> guestObservationUntil) {
        Map<LocalDate, ConversationRecontact> result = new LinkedHashMap<>();
        if (!properties.enabled()) {
            from.datesUntil(to).forEach(date -> result.put(date, ConversationRecontact.disabled()));
            return result;
        }

        int observationDays = properties.observationDays();
        Duration window = Duration.ofDays(observationDays);
        Instant asOf = now.toInstant().truncatedTo(ChronoUnit.MICROS);
        from.datesUntil(to).forEach(date -> {
            Instant dayStart = date.atStartOfDay(now.getZone()).toInstant();
            Instant dayEnd = date.plusDays(1).atStartOfDay(now.getZone()).toInstant();
            if (dayEnd.plus(window).isAfter(asOf)) {
                result.put(date, ConversationRecontact.observing(observationDays));
                return;
            }
            var counts = observation.read(dayStart, dayEnd, asOf, asOf, observationDays, guestObservationUntil);
            result.put(date, ConversationRecontact.observed(observationDays, counts));
        });
        return result;
    }
}
