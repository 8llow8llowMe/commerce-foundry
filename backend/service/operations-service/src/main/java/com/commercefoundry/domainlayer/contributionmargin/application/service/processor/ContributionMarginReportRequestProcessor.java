package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import com.commercefoundry.domainlayer.contributionmargin.application.exception.ContributionMarginReportErrorCode;
import com.commercefoundry.domainlayer.contributionmargin.application.exception.ContributionMarginReportException;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportJob;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.security.audit.AdminAuditLog;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
public class ContributionMarginReportRequestProcessor {

    private static final String AUDIT_ACTION = "CONTRIBUTION_MARGIN_REPORT_REGISTER";
    private static final String DEDUP_PREFIX = "contribution-margin-report:";

    private final Clock clock;
    private final ObjectMapper mapper;

    public JobRequest jobRequest(long memberId, String requestKey, Instant from, Instant to, CurrencyCode currency) {
        ContributionMarginOrderSourcePort.Query query = finishedApprovalPeriod(from, to, currency);
        var payload = mapper.createObjectNode().put("version", ContributionMarginReportJob.PAYLOAD_VERSION)
            .put("from", query.from().toString()).put("to", query.to().toString());
        if (query.currency() != null) {
            payload.put("currency", query.currency().name());
        }
        return new JobRequest(ContributionMarginReportJob.TYPE, mapper.writeValueAsString(payload), DEDUP_PREFIX + memberId + ":" + UUID.fromString(requestKey),
            memberId, 0, null);
    }

    public void requireSameRequest(Job job, JobRequest request) {
        if (!job.payloadJson().equals(request.payloadJson())) {
            throw new ContributionMarginReportException(ContributionMarginReportErrorCode.REQUEST_KEY_CONFLICT);
        }
    }

    public void audit(long memberId, Long jobId) {
        AdminAuditLog.write(AUDIT_ACTION, memberId, jobId == null ? null : AdminAuditLog.target("job", jobId), jobId != null);
    }

    private ContributionMarginOrderSourcePort.Query finishedApprovalPeriod(Instant from, Instant to, CurrencyCode currency) {
        ContributionMarginOrderSourcePort.Query query;
        try {
            query = new ContributionMarginOrderSourcePort.Query(from, to, currency);
        } catch (IllegalArgumentException invalid) {
            throw new ContributionMarginReportException(ContributionMarginReportErrorCode.INVALID_PERIOD);
        }
        if (query.to().isAfter(clock.instant())) {
            throw new ContributionMarginReportException(ContributionMarginReportErrorCode.INVALID_PERIOD);
        }
        return query;
    }
}
