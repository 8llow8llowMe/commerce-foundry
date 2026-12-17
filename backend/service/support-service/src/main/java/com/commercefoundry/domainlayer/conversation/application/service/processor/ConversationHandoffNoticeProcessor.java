package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.info.HandoffNoticeInfo;
import com.commercefoundry.domainlayer.conversation.domain.model.BusinessHours;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.global.properties.SupportBusinessHoursProperties;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 상담원 대기 안내 (#471) — 고객 대화 응답이 보일 때 계산하는 값이다. 이관 · 상태 전이 · 이벤트는 영업시간과 무관하다(밖이어도 WAITING_AGENT 로 가고 알림은 바로 나간다).
 * 영업시간이 꺼져 있거나 대화가 상담원 대기가 아니면 빈 값이다. 계산이 실패해도 조회 · 이관을 실패시키지 않고 안내만 뺀다.
 * 예상 응답 시간은 영업시간 안일 때만 싣는다 — 밖에서 다음 영업 시작 시각과 같이 나가면 고객이 헷갈린다.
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
            return Optional.of(HandoffNoticeInfo.outside(businessHours.nextOpenAt(now).orElse(null)));
        } catch (DateTimeException | ArithmeticException e) {
            // 시각 계산의 범위 · 변환 한계 — 설정이 아니라 시각 쪽 사정이라 안내만 뺀다
            log.warn("support handoff notice skipped. conversationId={}, exception={}", conversation.id(), e.getClass().getName());
            return Optional.empty();
        } catch (RuntimeException e) {
            // 그 밖은 버그다. 그래도 올려 보내지 않는다 — 이 계산은 이관 트랜잭션 안(ConversationWebFacade)에서 불리므로 올라가면 이관 · 이력 · outbox 가 롤백되고
            // 고객은 500 을 받는다. WS snapshot 이면 연결이 닫힌다. 스택과 함께 ERROR 로 남겨 고친다
            log.error("support handoff notice failed. conversationId={}", conversation.id(), e);
            return Optional.empty();
        }
    }
}
