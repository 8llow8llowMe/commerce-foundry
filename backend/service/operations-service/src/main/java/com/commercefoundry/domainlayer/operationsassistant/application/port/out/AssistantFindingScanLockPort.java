package com.commercefoundry.domainlayer.operationsassistant.application.port.out;

/** 운영 비서 탐지 스캔(#224 P1-3)의 인스턴스 간 단일 실행. 락을 얻지 못하면 {@code action} 을 실행하지 않고 돌아온다. */
public interface AssistantFindingScanLockPort {

    void runLocked(Runnable action);
}
