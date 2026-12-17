package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.info.HandoffNoticeInfo;
import com.commercefoundry.domainlayer.conversation.domain.model.BusinessHours;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.global.properties.SupportBusinessHoursProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 상담원 대기 안내 (#471) — 고객 대화 응답이 보일 때 계산하는 값이다. 이관 · 상태 전이 · 이벤트는 영업시간과 무관하다(밖이어도 WAITING_AGENT 로 가고 알림은 바로 나간다).
 * 영업시간이 꺼져 있거나 대화가 상담원 대기가 아니면 빈 값이다. 계산이 실패해도 조회 · 이관을 실패시키지 않고 안내만 뺀다.
 */
@Slf4j
@Component
public class ConversationHandoffNoticeProcessor {

    private final BusinessHours businessHours;
    private final Integer expectedResponseMinutes;
    private final Clock clock;

    public ConversationHandoffNoticeProcessor(SupportBusinessHoursProperties properties, Clock clock) {
        this.businessHours = properties.businessHours().orElse(null);
        this.expectedResponseMinutes = properties.expectedResponseMinutes();
        this.clock = clock;
    }

    public Optional<HandoffNoticeInfo> noticeFor(ConversationInfo conversation) {
        if (businessHours == null || conversation.status() != ConversationStatus.WAITING_AGENT) {
            return Optional.empty();
        }
        try {
            Instant now = clock.instant();
            if (businessHours.isOpen(now)) {
                return Optional.of(HandoffNoticeInfo.within(businessHours.closesAt(now).orElse(null), expectedResponseMinutes));
            }
            return Optional.of(HandoffNoticeInfo.outside(businessHours.nextOpenAt(now).orElse(null), expectedResponseMinutes));
        } catch (RuntimeException e) {
            log.warn("support handoff notice skipped. conversationId={}, exception={}", conversation.id(), e.getClass().getName());
            return Optional.empty();
        }
    }
}
