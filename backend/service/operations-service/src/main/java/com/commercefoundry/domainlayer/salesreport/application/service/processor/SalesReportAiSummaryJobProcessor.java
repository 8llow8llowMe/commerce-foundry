package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryFact;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSummaryInput;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportAiSummaryPort;
import com.commercefoundry.domainlayer.salesreport.application.service.SalesReportAiSummaryInputFacade;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** 확정 저장된 보고서의 후보를 읽은 뒤 트랜잭션 밖에서 AI가 선택한다. */
@Slf4j
@Component
@RequiredArgsConstructor
public class SalesReportAiSummaryJobProcessor implements JobHandler {

    private final SalesReportSummaryProcessor summaries;
    private final SalesReportAiSummaryInputFacade input;
    private final SalesReportAiSummaryPort ai;
    private final JobProperties jobs;

    @Override
    public String type() {
        return SalesReportSummaryProcessor.TYPE;
    }

    @Override
    public AdminPermission permission() {
        return AdminPermission.REPORT_READ;
    }

    @Override
    public String displayName() {
        return "매출 리포트 AI 요약";
    }

    @Override
    public JobHandlerOptions options() {
        return new JobHandlerOptions(null, 1, Duration.ofMinutes(15), 1);
    }

    @Override
    public JobOutcome execute(JobExecution execution) {
        if (!summaries.enabled()) {
            return JobOutcome.empty();
        }
        OptionalLong parentJobId = summaries.readParentJobId(execution.payloadJson());
        if (parentJobId.isEmpty()) {
            return JobOutcome.empty();
        }
        execution.checkpoint(20, "저장된 매출 리포트를 읽는 중");
        Optional<JobOutcome> outcome;
        try {
            outcome = summarize(parentJobId.getAsLong(), execution.jobId());
        } catch (RuntimeException ignored) {
            log.warn("sales report ai summary omitted. jobId={}", execution.jobId());
            outcome = Optional.empty();
        }
        execution.checkpoint(90, "매출 리포트 AI 요약을 처리하는 중");
        return outcome.orElseGet(JobOutcome::empty);
    }

    private Optional<JobOutcome> summarize(long parentJobId, long jobId) {
        return input.findInput(parentJobId).flatMap(source -> summarizeReport(parentJobId, jobId, source));
    }

    private Optional<JobOutcome> summarizeReport(long parentJobId, long jobId, SalesReportSummaryInput source) {
        List<SalesReportSummaryFact> facts = summaries.facts(source.report(), source.zeroSales());
        if (facts.size() < SalesReportSummaryFact.MIN_SELECTED) {
            return Optional.empty();
        }
        List<String> selection = ai.select(facts.stream().map(SalesReportSummaryFact::candidate).toList(), jobId);
        return summaries.writeResult(parentJobId, source.report().id(), facts, selection, source.zeroSales())
            .filter(json -> Job.payloadBytes(json) <= jobs.result().maxJsonBytes()).map(JobOutcome::new);
    }
}
