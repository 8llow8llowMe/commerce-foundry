package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingScanLockPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 운영 비서 탐지 스캔(#224 P1-3)의 인스턴스 간 단일 실행 경계. 종류별 탐지는 이 락 안에서 차례로 돈다. */
@Component
@RequiredArgsConstructor
public class AssistantFindingScanProcessor {

    private final AssistantFindingScanLockPort lock;

    /** 락을 얻으면 {@code action} 을 실행하고, 다른 인스턴스가 쥐고 있으면 아무것도 하지 않는다. */
    public void runLocked(Runnable action) {
        lock.runLocked(action);
    }
}
