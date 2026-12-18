package com.commercefoundry.domainlayer.operationsassistant.application.port.in;

/** 운영 비서 업무 할 일 탐지 스캔 한 번(#224 P1-3). 실패는 안에서 고정 사유 로그로 끝내고 호출자에게 던지지 않는다. */
public interface AssistantFindingScanSchedulerUseCase {

    void scan();
}
