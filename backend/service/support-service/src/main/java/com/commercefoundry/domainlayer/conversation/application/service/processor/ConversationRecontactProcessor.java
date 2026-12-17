package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontact;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontactCounts;
import com.commercefoundry.global.properties.SupportRecontactMetricsProperties;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 어드민 일별 지표의 재문의율 칸 판정 (#472). 저장소를 읽지 않는 순수 판정이다 — 날짜마다 관측이 필요한지 정하고 관측 결과를 상태로 조합한다.
 * 관측(짧은 읽기 트랜잭션)은 호출한 Facade 가 {@link ConversationRecontactObservationProcessor#read} 로 날짜마다 한다.
 * 상담 스냅숏(rebuild)은 운영에서 부르는 곳이 없으므로 AI 응답 실패율과 같이 조회 시점에 읽고 저장하지 않는다.
 */
@Service
@RequiredArgsConstructor
public class ConversationRecontactProcessor {

    private final SupportRecontactMetricsProperties properties;

    /**
     * 요청 기간의 날짜마다 판정한다(날짜 오름차순). 꺼져 있으면 {@code DISABLED}, 그 날짜의 다음 자정 + N × 24시간이 {@code now} 보다 늦으면 {@code OBSERVING} 이고
     * 둘 다 {@link Day#settled()} 로 끝나 저장소를 읽지 않는다. 관측이 끝난 날만 [그 날 자정, 다음 자정) 의 {@link Day#window()} 를 가진다.
     * 날짜 경계는 {@code now} 의 시간대를 쓴다. 컷오프는 마이크로초로 절사한 {@code now} 다 — 자정 + N일은 마이크로초 경계라 절사해도 관측 완료 판정이 바뀌지 않는다.
     */
    public List<Day> judge(LocalDate from, LocalDate to, ZonedDateTime now) {
        if (!properties.enabled()) {
            return from.datesUntil(to).map(date -> new Day(date, ConversationRecontact.disabled(), null)).toList();
        }

        int observationDays = properties.observationDays();
        Duration window = Duration.ofDays(observationDays);
        Instant asOf = now.toInstant().truncatedTo(ChronoUnit.MICROS);
        return from.datesUntil(to).map(date -> {
            Instant dayStart = date.atStartOfDay(now.getZone()).toInstant();
            Instant dayEnd = date.plusDays(1).atStartOfDay(now.getZone()).toInstant();
            if (dayEnd.plus(window).isAfter(asOf)) {
                return new Day(date, ConversationRecontact.observing(observationDays), null);
            }
            return new Day(date, null, new Window(dayStart, dayEnd, asOf, observationDays));
        }).toList();
    }

    /** 관측한 날의 결과를 상태로 조합한다 — 분모가 0이면 {@code NO_ELIGIBLE_TERMINALS}, 양수면 {@code OBSERVED}. */
    public ConversationRecontact observed(Window window, ConversationRecontactCounts counts) {
        return ConversationRecontact.observed(window.observationDays(), counts);
    }

    /** 날짜 하나의 판정. {@code settled} 와 {@code window} 중 정확히 하나만 있다. */
    public record Day(LocalDate date, ConversationRecontact settled, Window window) {
        public Day {
            if ((settled == null) == (window == null)) {
                throw new IllegalArgumentException("재문의 판정은 확정 상태와 관측 창 중 하나만 가집니다.");
            }
        }
    }

    /** 관측할 날의 [from, to) 첫 종료 구간, 컷오프(마이크로초 절사), 관측 창 N. */
    public record Window(Instant from, Instant to, Instant asOf, int observationDays) {
    }
}
