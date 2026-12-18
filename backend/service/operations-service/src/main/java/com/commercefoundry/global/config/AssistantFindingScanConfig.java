package com.commercefoundry.global.config;

import com.commercefoundry.global.properties.AssistantFindingProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** 운영 비서 업무 할 일 탐지(#224 P1-3) 전용 1스레드 스케줄러. 스캔 게이트가 꺼져 있으면 스레드를 만들지 않는다. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AssistantFindingProperties.class)
public class AssistantFindingScanConfig {

    @Bean(defaultCandidate = false)
    @ConditionalOnBooleanProperty("operations.assistant.findings.scan.enabled")
    public ThreadPoolTaskScheduler assistantFindingScanTaskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("assistant-finding-scan-");
        // 종료 이벤트에서 SSE 전달이 먼저 차단된다. 스캔 중 HTTP 의 강제 종료 시한은 보장하지 않는다 — 버려진 스캔은 다음 기동에서 처음부터 다시 읽는다.
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        scheduler.setAwaitTerminationSeconds(15);
        return scheduler;
    }
}
