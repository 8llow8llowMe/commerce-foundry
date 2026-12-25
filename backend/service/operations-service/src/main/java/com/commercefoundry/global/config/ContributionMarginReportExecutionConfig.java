package com.commercefoundry.global.config;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortEvidence;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort;
import com.commercefoundry.domainlayer.contributionmargin.application.service.ContributionMarginReportExecutionFacade;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginCohortObservationProcessor;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginOrderCohortProcessor;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginReportExecutionGate;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginReportJobProcessor;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginReportReadProcessor;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.ObjectMapper;

/**
 * 핸들러와 포트는 설정과 무관하게 등록한다. 설정으로 빈을 켜고 끄면 롤링 배포 중 꺼진 인스턴스가 실행 신호를 받아 DLT로 보낸다.
 * 설정({@link ContributionMarginReportExecutionGate})은 접수만 막는다. 자동 설정은 다른 빈 정의 뒤에 처리되므로 시험의 대역 포트가 우선한다.
 */
@AutoConfiguration
public class ContributionMarginReportExecutionConfig {

    /** 포트 타입은 Facade가 다루지 않는다. 관측과 본문 검증은 여기서 잇고, 소유권 확인과 고정은 Facade가 맡는다. */
    @Bean
    @ConditionalOnMissingBean
    VerifiedContributionMarginCohortPort verifiedContributionMarginCohorts(ContributionMarginReportExecutionFacade executions,
        ContributionMarginCohortObservationProcessor observations) {
        return (attempt, query) -> executions.load(attempt, () -> ContributionMarginCohortEvidence.capture(attempt.jobId(), attempt.number(), query,
            observations.observe(query))).toCohort(attempt.jobId(), query);
    }

    @Bean
    ContributionMarginReportJobProcessor contributionMarginReportJobProcessor(VerifiedContributionMarginCohortPort source,
        ContributionMarginOrderCohortProcessor cohorts, ContributionMarginReportReadProcessor reportReads, ObjectMapper mapper) {
        return new ContributionMarginReportJobProcessor(source, cohorts, reportReads, mapper);
    }

    @Bean
    ContributionMarginReportSchemaGuard contributionMarginReportSchemaGuard(DataSource dataSource, ContributionMarginReportExecutionGate gate) {
        return new ContributionMarginReportSchemaGuard(dataSource, gate);
    }
}
