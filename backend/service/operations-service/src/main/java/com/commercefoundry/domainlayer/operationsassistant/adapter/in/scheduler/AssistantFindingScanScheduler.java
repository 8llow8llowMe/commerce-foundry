package com.commercefoundry.domainlayer.operationsassistant.adapter.in.scheduler;

import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantFindingScanSchedulerUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 운영 비서 업무 할 일 탐지 정기 스캔(#224 P1-3). {@code operations.assistant.findings.scan.enabled=true} 일 때만 전용 1스레드 스케줄러에 등록된다.
 * 종류별 탐지는 각자의 플래그(예: {@code overdue-fulfillment.enabled})가 따로 켠다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnBooleanProperty("operations.assistant.findings.scan.enabled")
public class AssistantFindingScanScheduler {

    private final AssistantFindingScanSchedulerUseCase useCase;

    @Scheduled(scheduler = "assistantFindingScanTaskScheduler",
        initialDelayString = "${operations.assistant.findings.scan.initial-delay:2m}",
        fixedDelayString = "${operations.assistant.findings.scan.fixed-delay:10m}")
    public void scan() {
        try {
            useCase.scan();
        } catch (RuntimeException ignored) {
            // 예외 원문(원격 본문 · 주문 정보가 섞일 수 있음)을 남기지 않는다. 다음 주기에 처음부터 다시 읽는다.
            log.warn("assistant_finding_scan_tick_failed");
        }
    }
}
