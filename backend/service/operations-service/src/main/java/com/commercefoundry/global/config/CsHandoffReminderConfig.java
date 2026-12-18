package com.commercefoundry.global.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 상담 장기 미수락 재알림(#471 PR-2b) 전용 1스레드 스케줄러. 이관 알림 · 재알림 게이트가 둘 다 켜져 있지 않으면 스레드를 만들지 않는다.
 * 설정 바인딩({@code CsHandoffAlertProperties})은 {@link CsHandoffAlertConfig} 가 켠다.
 */
@Configuration(proxyBeanMethods = false)
public class CsHandoffReminderConfig {
    @Bean(defaultCandidate = false)
    @ConditionalOnBooleanProperty(name = {"operations.notifications.cs-handoff-alert.enabled", "operations.notifications.cs-handoff-alert.reminder.enabled"})
    public ThreadPoolTaskScheduler csHandoffReminderTaskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("cs-handoff-reminder-");
        // 종료 이벤트에서 SSE 전달이 먼저 차단된다. 버려진 주기는 다음 기동에서 처음부터 다시 읽는다 — 커밋된 대화는 억제 기록이 다시 알리지 않게 한다.
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        scheduler.setAwaitTerminationSeconds(15);
        return scheduler;
    }
}
