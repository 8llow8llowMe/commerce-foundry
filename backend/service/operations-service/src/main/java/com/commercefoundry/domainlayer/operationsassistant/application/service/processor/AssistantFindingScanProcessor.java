package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingScanLockPort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 운영 비서 탐지 스캔(#224 P1-3 · P2)의 인스턴스 간 단일 실행 경계. 락은 종류마다 따로이고, 한 스캔 주기 안에서 종류별 탐지는 각자의 락 안에서 차례로 돈다. */
@Component
@RequiredArgsConstructor
public class AssistantFindingScanProcessor {

    private final AssistantFindingScanLockPort lock;

    /** 그 종류의 락을 얻으면 {@code action} 을 실행하고, 다른 인스턴스가 쥐고 있으면 아무것도 하지 않는다. */
    public void runLocked(AssistantFindingType type, Runnable action) {
        lock.runLocked(type, action);
    }
}
