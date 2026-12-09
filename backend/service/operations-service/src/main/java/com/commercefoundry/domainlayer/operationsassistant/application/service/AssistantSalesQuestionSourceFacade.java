package com.commercefoundry.domainlayer.operationsassistant.application.service;

import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_MISMATCH;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_REPORT_UNVERIFIED;
import static com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade.JOB_TYPE;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView.Scope;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView.SourceJobStatus;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Source;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesSnapshotProcessor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 저장된 질문과 매출 근거의 읽기 경계. 작업 등록 및 처리기 선택과 독립적이다. */
@Service
@RequiredArgsConstructor
public class AssistantSalesQuestionSourceFacade {

    private static final String EXECUTION_INVALID = "ASSISTANT_SALES_EXECUTION_INVALID";
    private static final String PAYLOAD_INVALID = "ASSISTANT_SALES_PAYLOAD_INVALID";
    private static final String SOURCE_UNAVAILABLE = "ASSISTANT_SALES_SOURCE_UNAVAILABLE";
    private static final LocalDate FIRST_DATE = LocalDate.of(1, 1, 1);
    private static final LocalDate LAST_DATE = LocalDate.of(9999, 12, 31);

    private final Clock clock;
    private final ObjectMapper mapper;
    private final JobContextReadProcessor jobs;
    private final SalesReportStoreProcessor reports;
    private final AssistantSalesSnapshotProcessor snapshots;

    /** 현재 권한을 확인할 대상을 커밋된 실행 행에서 읽는다. */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public long executionRequester(JobExecution execution) {
        var question = requireRunningQuestion(execution);
        requireStoredScope(question);
        return question.requestedByMemberId();
    }

    /** 권한 조회 도중 실행을 잃었으면 원천을 읽지 않는다. */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public JobOutcome observeQuestion(JobExecution execution, long requesterId, AssistantSalesQuestionExecutionAccess access) {
        var question = requireRunningQuestion(execution);
        if (question.requestedByMemberId() != requesterId) {
            throw new JobExecutionException(EXECUTION_INVALID, false);
        }
        if (access == AssistantSalesQuestionExecutionAccess.DENIED) {
            throw new JobExecutionException("ASSISTANT_SALES_ACCESS_DENIED", false);
        }
        if (access != AssistantSalesQuestionExecutionAccess.GRANTED) {
            throw new JobExecutionException("ASSISTANT_SALES_ACCESS_UNAVAILABLE", true);
        }
        var source = readSourceAnswer(requireStoredScope(question));
        if (source.sourceJobStatus() == SourceJobStatus.UNAVAILABLE) {
            throw new JobExecutionException(SOURCE_UNAVAILABLE, false);
        }
        execution.checkpoint(90, "연결된 매출 리포트를 확인했습니다.");
        return JobOutcome.empty();
    }

    private Job requireRunningQuestion(JobExecution execution) {
        if (!JOB_TYPE.equals(execution.type()) || execution.jobId() <= 0) {
            throw new JobExecutionException(EXECUTION_INVALID, false);
        }
        execution.checkpoint(10, "저장된 질문을 확인하는 중");
        var question = jobs.findById(execution.jobId())
            .filter(job -> job.id() == execution.jobId() && JOB_TYPE.equals(job.type()) && job.status() == JobStatus.RUNNING
                && job.attempt() == execution.attempt() && job.payloadJson().equals(execution.payloadJson())
                && job.requestedByMemberId() != null && job.requestedByMemberId() > 0)
            .orElseThrow(() -> new JobExecutionException(EXECUTION_INVALID, false));
        if (!question.isOwnedBy(execution.workerId(), execution.attempt()) || !question.leaseExpiresAt().isAfter(clock.instant())) {
            throw new JobCancelledException(JobCancelledException.Reason.LEASE_LOST);
        }
        if (question.cancelRequested()) {
            throw new JobCancelledException(JobCancelledException.Reason.CANCEL_REQUESTED);
        }
        return question;
    }

    private EvidenceScope requireStoredScope(Job question) {
        return readStoredScope(question.payloadJson(), question.startedAt())
            .orElseThrow(() -> new JobExecutionException(PAYLOAD_INVALID, false));
    }

    AssistantSalesAnswerView readSourceAnswer(EvidenceScope input) {
        long jobId = input.jobId;
        var scope = new Scope(input.period.type().name(), input.period.startDate(), input.period.endDate(), input.zone.getId(), input.currency, jobId);
        var observed = jobs.findById(jobId).filter(job -> job.id() == jobId && SalesReportJobProcessor.TYPE.equals(job.type()));
        if (observed.isEmpty()) {
            return new AssistantSalesAnswerView(scope, SourceJobStatus.UNAVAILABLE, null, null);
        }

        var job = observed.get();
        var status = switch (job.status()) {
            case QUEUED -> job.errorCode() == null ? SourceJobStatus.QUEUED : SourceJobStatus.RETRY_WAITING;
            case RUNNING -> SourceJobStatus.RUNNING;
            case FAILED -> Job.LEASE_EXPIRED.equals(job.errorCode()) ? SourceJobStatus.LEASE_EXPIRED : SourceJobStatus.FAILED;
            case CANCELLED -> SourceJobStatus.CANCELLED;
            case SUCCEEDED -> SourceJobStatus.SUCCEEDED;
        };
        Instant retryScheduledAt = status == SourceJobStatus.RETRY_WAITING ? job.scheduledAt() : null;
        if (status != SourceJobStatus.SUCCEEDED) {
            return new AssistantSalesAnswerView(scope, status, retryScheduledAt, null);
        }

        var evidence = readEvidence(input, job.resultJson());
        if (evidence.status() == SOURCE_MISMATCH) {
            evidence = AssistantSalesQuestionEvidence.unavailable(SOURCE_MISMATCH, input.currency, Source.job(jobId));
        }
        return new AssistantSalesAnswerView(scope, status, null, evidence);
    }

    AssistantSalesQuestionEvidence readEvidence(EvidenceScope input, String resultJson) {
        long jobId = input.jobId;
        if (resultJson == null) {
            return AssistantSalesQuestionEvidence.unavailable(SOURCE_REPORT_UNVERIFIED, input.currency, Source.job(jobId));
        }
        return reports.findForJobResult(jobId, resultJson)
            .map(report -> snapshots.read(report, jobId, input.period, input.zone, input.currency))
            .orElseGet(() -> AssistantSalesQuestionEvidence.unavailable(SOURCE_REPORT_UNVERIFIED, input.currency, Source.job(jobId)));
    }

    Optional<EvidenceScope> readStoredScope(String payloadJson, Instant observedAt) {
        try {
            JsonNode payload = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(payloadJson);
            if (payload == null || !payload.isObject() || payload.size() != 7 || !"NET_SALES".equals(requiredString(payload, "metric"))) {
                return Optional.empty();
            }
            var type = SalesReportPeriod.Type.valueOf(requiredString(payload, "periodType"));
            String startDate = requiredString(payload, "startDate");
            String endDate = requiredString(payload, "endDate");
            String zoneId = requiredString(payload, "zone");
            var start = LocalDate.parse(startDate);
            var end = LocalDate.parse(endDate);
            var zone = ZoneId.of(zoneId);
            var currency = CurrencyCode.valueOf(requiredString(payload, "currency"));
            String sourceJobId = requiredString(payload, "sourceSalesReportJobId");
            if (!supported(start) || !supported(end) || !start.toString().equals(startDate) || !end.toString().equals(endDate)
                || !zone.getId().equals(zoneId) || !sourceJobId.matches("[1-9][0-9]{0,18}")
                || (currency != CurrencyCode.KRW && currency != CurrencyCode.USD)) {
                return Optional.empty();
            }
            var period = SalesReportPeriod.containing(type, start);
            if (!period.startDate().equals(start) || !period.endDate().equals(end) || !period.isFinishedBefore(LocalDate.ofInstant(observedAt, zone))) {
                return Optional.empty();
            }
            return Optional.of(new EvidenceScope(period, zone, currency, Long.parseLong(sourceJobId)));
        } catch (JacksonException | IllegalArgumentException | DateTimeException exception) {
            return Optional.empty();
        }
    }

    private static String requiredString(JsonNode payload, String field) {
        JsonNode value = payload.path(field);
        if (!value.isString()) {
            throw new IllegalArgumentException("순매출 질문의 저장 입력이 올바르지 않습니다.");
        }
        return value.stringValue();
    }

    static boolean supported(LocalDate date) {
        return !date.isBefore(FIRST_DATE) && !date.isAfter(LAST_DATE);
    }

    record EvidenceScope(SalesReportPeriod period, ZoneId zone, CurrencyCode currency, long jobId) {
    }
}
