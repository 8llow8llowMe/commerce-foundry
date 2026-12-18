package com.commercefoundry.domainlayer.operationsassistant.application.port.out;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;

/**
 * 운영 비서 탐지 스캔(#224 P1-3 · P2)의 인스턴스 간 단일 실행. 락은 종류마다 따로다 — 한 종류의 긴 스캔이 다른 종류를 막지 않는다.
 * 락을 얻지 못하면 {@code action} 을 실행하지 않고 돌아온다.
 */
public interface AssistantFindingScanLockPort {

    void runLocked(AssistantFindingType type, Runnable action);
}
