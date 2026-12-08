package com.commercefoundry.global.config;

import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginOrderCohortProcessor;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginReportJobProcessor;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginReportReadProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.ObjectMapper;

@AutoConfiguration
@ConditionalOnBean(VerifiedContributionMarginCohortPort.class)
public class ContributionMarginReportExecutionConfig {

    @Bean
    ContributionMarginReportJobProcessor contributionMarginReportJobProcessor(VerifiedContributionMarginCohortPort source,
        ContributionMarginOrderCohortProcessor cohorts, ContributionMarginReportReadProcessor reportReads, ObjectMapper mapper) {
        return new ContributionMarginReportJobProcessor(source, cohorts, reportReads, mapper);
    }
}
