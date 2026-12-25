package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 새 리포트 접수만 막는다. 핸들러는 항상 등록되므로 꺼도 이미 접수한 작업은 끝까지 실행된다. */
@Component
public class ContributionMarginReportExecutionGate {

    private final boolean enabled;

    public ContributionMarginReportExecutionGate(@Value("${operations.contribution-margin.report.execution-enabled:false}") boolean enabled) {
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }
}
