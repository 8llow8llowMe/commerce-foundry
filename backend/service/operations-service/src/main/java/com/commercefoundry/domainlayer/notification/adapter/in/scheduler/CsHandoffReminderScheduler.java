package com.commercefoundry.domainlayer.notification.adapter.in.scheduler;

import com.commercefoundry.domainlayer.notification.application.port.in.CsHandoffReminderSchedulerUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 상담 장기 미수락 재알림(#471 PR-2b). 이관 알림({@code operations.notifications.cs-handoff-alert.enabled})과
 * 재알림({@code ….cs-handoff-alert.reminder.enabled}, env {@code OPERATIONS_CS_HANDOFF_REMINDER_ENABLED})이 둘 다 켜져야 전용 1스레드 스케줄러에 등록된다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnBooleanProperty(name = {"operations.notifications.cs-handoff-alert.enabled", "operations.notifications.cs-handoff-alert.reminder.enabled"})
public class CsHandoffReminderScheduler {
    private final CsHandoffReminderSchedulerUseCase useCase;

    @Scheduled(scheduler = "csHandoffReminderTaskScheduler",
        initialDelayString = "${operations.notifications.cs-handoff-alert.reminder.initial-delay:2m}",
        fixedDelayString = "${operations.notifications.cs-handoff-alert.reminder.fixed-delay:5m}")
    public void observe() {
        try {
            useCase.observe();
        } catch (RuntimeException ignored) {
            // 예외 원문(원격 본문 · 대화 아이디가 섞일 수 있음)을 남기지 않는다. 다음 주기에 처음부터 다시 읽는다.
            log.warn("cs_handoff_reminder_tick_failed");
        }
    }
}
