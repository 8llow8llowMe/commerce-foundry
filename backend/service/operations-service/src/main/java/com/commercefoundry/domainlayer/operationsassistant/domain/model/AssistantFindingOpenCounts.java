package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import java.util.List;

/**
 * 한 탐지 종류에서 지금 {@code OPEN} 인 결과의 심각도별 건수 (#224). 원천 아이디 없이 건수만 담는다.
 */
public record AssistantFindingOpenCounts(long info, long warning, long critical) {

    /** 급한 것부터 — {@link AssistantFinding.Severity} 는 가벼운 것부터 선언한다. 값이 늘면 여기에도 저절로 들어온다. */
    public static final List<AssistantFinding.Severity> MOST_URGENT_FIRST = List.of(AssistantFinding.Severity.values()).reversed();

    public AssistantFindingOpenCounts {
        if (info < 0 || warning < 0 || critical < 0) {
            throw new IllegalArgumentException("탐지 결과 건수는 0 이상이어야 합니다.");
        }
    }

    public long total() {
        return info + warning + critical;
    }

    public long count(AssistantFinding.Severity severity) {
        return switch (severity) {
            case INFO -> info;
            case WARNING -> warning;
            case CRITICAL -> critical;
        };
    }
}
