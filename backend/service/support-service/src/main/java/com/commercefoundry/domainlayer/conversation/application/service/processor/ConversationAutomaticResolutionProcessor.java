package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAutomaticResolution;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAutomaticResolutionCounts;
import com.commercefoundry.global.properties.SupportAutomaticResolutionMetricsProperties;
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
 * 어드민 일별 지표의 AI 자동 해결률 칸 판정 (#1783). 저장소를 읽지 않는 순수 판정이다 — 날짜마다 관측이 필요한지 정하고 관측 결과를 상태로 조합한다.
 * 관측은 호출한 Facade 가 {@link ConversationAutomaticResolutionObservationProcessor#read} 로 날짜마다 한다. 관측 창 N 은 재문의율과 같은 설정을 쓴다.
 */
@Service
@RequiredArgsConstructor
public class ConversationAutomaticResolutionProcessor {

    private final SupportAutomaticResolutionMetricsProperties properties;
    private final SupportRecontactMetricsProperties recontactProperties;

    /**
     * 요청 기간의 날짜마다 판정한다(날짜 오름차순). 근거 시작일이 없으면 {@code DISABLED}, 시작일 전이면 {@code BEFORE_EVIDENCE}, 그 날짜의 다음 자정 +
     * N × 24시간이 {@code now} 보다 늦으면 {@code OBSERVING} 이고 셋 다 {@link Day#settled()} 로 끝나 저장소를 읽지 않는다.
     * 날짜 경계는 {@code now} 의 시간대를, 컷오프는 마이크로초로 절사한 {@code now} 를 쓴다.
     */
    public List<Day> judge(LocalDate from, LocalDate to, ZonedDateTime now) {
        LocalDate evidenceFrom = properties.evidenceFrom();
        if (evidenceFrom == null) {
            return from.datesUntil(to).map(date -> new Day(date, ConversationAutomaticResolution.disabled(), null)).toList();
        }

        int observationDays = recontactProperties.observationDays();
        Duration window = Duration.ofDays(observationDays);
        Instant asOf = now.toInstant().truncatedTo(ChronoUnit.MICROS);
        return from.datesUntil(to).map(date -> {
            if (date.isBefore(evidenceFrom)) {
                return new Day(date, ConversationAutomaticResolution.beforeEvidence(observationDays), null);
            }
            Instant dayStart = date.atStartOfDay(now.getZone()).toInstant();
            Instant dayEnd = date.plusDays(1).atStartOfDay(now.getZone()).toInstant();
            if (dayEnd.plus(window).isAfter(asOf)) {
                return new Day(date, ConversationAutomaticResolution.observing(observationDays), null);
            }
            return new Day(date, null, new Window(dayStart, dayEnd, asOf, observationDays));
        }).toList();
    }

    /** 관측한 날의 결과를 상태로 조합한다 — 분모가 0이면 {@code NO_ELIGIBLE_TERMINALS}, 양수면 {@code OBSERVED}. */
    public ConversationAutomaticResolution observed(Window window, ConversationAutomaticResolutionCounts counts) {
        return ConversationAutomaticResolution.observed(window.observationDays(), counts);
    }

    /** 날짜 하나의 판정. {@code settled} 와 {@code window} 중 정확히 하나만 있다. */
    public record Day(LocalDate date, ConversationAutomaticResolution settled, Window window) {
        public Day {
            if ((settled == null) == (window == null)) {
                throw new IllegalArgumentException("자동 해결 판정은 확정 상태와 관측 창 중 하나만 가집니다.");
            }
        }
    }

    /** 관측할 날의 [from, to) 첫 종료 구간, 컷오프(마이크로초 절사), 관측 창 N. */
    public record Window(Instant from, Instant to, Instant asOf, int observationDays) {
    }
}
