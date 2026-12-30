package com.commercefoundry.domainlayer.operationsassistant.domain.model;

/**
 * 한 탐지 종류에서 지금 {@code OPEN} 인 결과의 심각도별 건수 (#224). 원천 아이디 없이 건수만 담는다.
 */
public record AssistantFindingOpenCounts(long info, long warning, long critical) {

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
