package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAutomaticResolutionProcessor.Day;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAutomaticResolutionProcessor.Window;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAutomaticResolution;
import com.commercefoundry.global.properties.SupportAutomaticResolutionMetricsProperties;
import com.commercefoundry.global.properties.SupportRecontactMetricsProperties;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

/** 자동 해결률 칸 판정은 저장소를 모른다 (#1783). 날짜 반복 · 503 은 Facade 시험, 관측은 PostgreSQL 시험이 본다. */
class ConversationAutomaticResolutionProcessorTest {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDate EVIDENCE_FROM = LocalDate.of(2026, 12, 8);

    @Test
    void anUnsetEvidenceDateDisablesEveryDayEvenIfRecontactIsEnabled() {
        var now = EVIDENCE_FROM.plusDays(30).atStartOfDay(SEOUL);

        assertThat(processor(null).judge(EVIDENCE_FROM, EVIDENCE_FROM.plusDays(2), now)).containsExactly(
            new Day(EVIDENCE_FROM, ConversationAutomaticResolution.disabled(), null),
            new Day(EVIDENCE_FROM.plusDays(1), ConversationAutomaticResolution.disabled(), null));
    }

    @Test
    void separatesDaysBeforeEvidenceFromMatureAndOngoingDays() {
        // 12-08 의 다음 자정 + 7일 = 12-16 00:00 이 조회 시각과 같아 관측이 끝났고 12-09 는 관측 중이다.
        ZonedDateTime now = LocalDate.of(2026, 12, 16).atStartOfDay(SEOUL);

        assertThat(processor(EVIDENCE_FROM).judge(EVIDENCE_FROM.minusDays(1), EVIDENCE_FROM.plusDays(2), now)).containsExactly(
            new Day(EVIDENCE_FROM.minusDays(1), ConversationAutomaticResolution.beforeEvidence(7), null),
            new Day(EVIDENCE_FROM, null,
                new Window(Instant.parse("2026-12-07T15:00:00Z"), Instant.parse("2026-12-08T15:00:00Z"), now.toInstant(), 7)),
            new Day(EVIDENCE_FROM.plusDays(1), ConversationAutomaticResolution.observing(7), null));
        assertThat(processor(EVIDENCE_FROM).judge(EVIDENCE_FROM, EVIDENCE_FROM.plusDays(1), now.minusNanos(1)))
            .containsExactly(new Day(EVIDENCE_FROM, ConversationAutomaticResolution.observing(7), null));
    }

    private static ConversationAutomaticResolutionProcessor processor(LocalDate evidenceFrom) {
        return new ConversationAutomaticResolutionProcessor(new SupportAutomaticResolutionMetricsProperties(evidenceFrom),
            new SupportRecontactMetricsProperties(true, 7));
    }
}
