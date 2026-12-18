package com.commercefoundry.domainlayer.operationsassistant.application.model;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;

/**
 * 어드민 탐지 결과 목록의 상태 조건 ({@code @RequestParam}, 기본 {@code OPEN}). 값은 {@link AssistantFinding.Status} 와 같다 — 컨트롤러가 domain 타입을 쓰지 않으므로
 * (H1) 입력 타입을 application/model 에 두고 Processor 가 domain 으로 바꾼다.
 */
public enum AssistantFindingStatusFilter {

    OPEN,
    RESOLVED,
    EXPIRED;

    public AssistantFinding.Status toStatus() {
        return AssistantFinding.Status.valueOf(name());
    }
}
