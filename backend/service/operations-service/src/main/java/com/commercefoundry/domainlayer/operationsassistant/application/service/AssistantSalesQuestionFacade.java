package com.commercefoundry.domainlayer.operationsassistant.application.service;

import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_JOB_MISSING;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_MISMATCH;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_REPORT_UNVERIFIED;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView.Scope;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView.SourceJobStatus;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Source;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesSubmissionView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesSubmissionView.Status;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesSnapshotProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** 검증된 관리자 주체로 내부 순매출 질문을 준비하고, 확정 생성 작업에 연결된 저장 근거를 읽는다. */
@Service
@RequiredArgsConstructor
public class AssistantSalesQuestionFacade {

    public static final String JOB_TYPE = "ASSISTANT_SALES_QUESTION";
    private static final String DEDUP_PREFIX = "assistant-sales-question:";
    private static final LocalDate FIRST_DATE = LocalDate.of(1, 1, 1);
    private static final LocalDate LAST_DATE = LocalDate.of(9999, 12, 31);

    private final SalesReportProperties properties;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final JobContextReadProcessor jobs;
    private final JobRegistrationProcessor registration;
    private final SalesReportStoreProcessor reports;
    private final AssistantSalesSnapshotProcessor snapshots;

    public Prepared prepare(MemberPrincipal principal, Question question) {
        long memberId = requireReportRead(principal);
        if (question == null) {
            throw new IllegalArgumentException("순매출 질문 입력이 필요합니다.");
        }
        ZoneId zone = properties.zone();
        LocalDate today = LocalDate.now(clock.withZone(zone));
        SalesReportPeriod period = question.date() == null
            ? SalesReportPeriod.latestFinished(question.periodType(), today)
            : SalesReportPeriod.containing(question.periodType(), question.date());
        if (!supported(period.startDate()) || !supported(period.endDate()) || !period.isFinishedBefore(today)) {
            throw new IllegalArgumentException("매장 시간대에서 끝난 기간만 지정할 수 있습니다.");
        }
        return new Prepared(memberId, period, zone, question.currency(), question.sourceSalesReportJobId(), question.requestKey());
    }

    /** 장래 작업 등록에 넘길 입력값을 만든다. 준비할 때 확정한 기간과 시간대를 유지한다. */
    public JobRequest toJobRequest(MemberPrincipal principal, Prepared prepared) {
        requireOwner(principal, prepared);
        var payload = mapper.createObjectNode()
            .put("metric", "NET_SALES")
            .put("periodType", prepared.period.type().name())
            .put("startDate", prepared.period.startDate().toString())
            .put("endDate", prepared.period.endDate().toString())
            .put("zone", prepared.zone.getId())
            .put("currency", prepared.currency.name())
            .put("sourceSalesReportJobId", Long.toString(prepared.sourceSalesReportJobId));
        return new JobRequest(JOB_TYPE, mapper.writeValueAsString(payload), DEDUP_PREFIX + prepared.memberId + ":" + prepared.requestKey,
            prepared.memberId, 0, null);
    }

    /** 요청자 범위에서 이미 커밋된 활성 작업만 대조한다. 종료 뒤에는 활성 키가 해제된다. */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public AssistantSalesSubmissionView reviewSubmission(MemberPrincipal principal, Prepared prepared) {
        var request = toJobRequest(principal, prepared);
        var observed = registration.findActiveByDedupKey(request.type(), request.dedupKey());
        if (observed.isEmpty()) {
            return new AssistantSalesSubmissionView(Status.AWAITING_REGISTRATION_POLICY, null);
        }

        var active = observed.get();
        if (active.id() <= 0 || !request.type().equals(active.type()) || !request.dedupKey().equals(active.activeDedupKey())
            || !request.requestedByMemberId().equals(active.requestedByMemberId())) {
            throw new AccessDeniedException("순매출 질문의 활성 작업을 조회할 수 없습니다.");
        }
        if (!request.payloadJson().equals(active.payloadJson())) {
            return new AssistantSalesSubmissionView(Status.REQUEST_CONFLICT, null);
        }
        return new AssistantSalesSubmissionView(Status.SAME_ACTIVE_REQUEST, active.id());
    }

    /** 두 원천 Processor가 각자의 읽기 트랜잭션을 열고 확정 작업의 결과와 변경하지 않는 리포트를 제공한다. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AssistantSalesQuestionEvidence read(MemberPrincipal principal, Prepared prepared) {
        requireOwner(principal, prepared);
        long jobId = prepared.sourceSalesReportJobId;
        var result = jobs.findSucceededResult(jobId, SalesReportJobProcessor.TYPE);
        if (result.isEmpty()) {
            return AssistantSalesQuestionEvidence.unavailable(SOURCE_JOB_MISSING, prepared.currency, Source.job(jobId));
        }
        return readEvidence(prepared, result.get().resultJson());
    }

    /** 요청자의 질문 범위에서 원천 작업 상태와 성공한 저장 근거를 한 읽기 경계에서 관측한다. */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public AssistantSalesAnswerView readAnswer(MemberPrincipal principal, Prepared prepared) {
        requireOwner(principal, prepared);
        long jobId = prepared.sourceSalesReportJobId;
        var scope = new Scope(prepared.period.type().name(), prepared.period.startDate(), prepared.period.endDate(), prepared.zone.getId(),
            prepared.currency, jobId);
        var observed = jobs.findById(jobId).filter(job -> job.id() == jobId && SalesReportJobProcessor.TYPE.equals(job.type()));
        if (observed.isEmpty()) {
            return new AssistantSalesAnswerView(scope, SourceJobStatus.UNAVAILABLE, null, null);
        }

        var job = observed.get();
        var status = switch (job.status()) {
            case QUEUED -> job.errorCode() == null ? SourceJobStatus.QUEUED : SourceJobStatus.RETRY_WAITING;
            case RUNNING -> SourceJobStatus.RUNNING;
            case FAILED -> SourceJobStatus.FAILED;
            case CANCELLED -> SourceJobStatus.CANCELLED;
            case SUCCEEDED -> SourceJobStatus.SUCCEEDED;
        };
        Instant retryScheduledAt = status == SourceJobStatus.RETRY_WAITING ? job.scheduledAt() : null;
        if (status != SourceJobStatus.SUCCEEDED) {
            return new AssistantSalesAnswerView(scope, status, retryScheduledAt, null);
        }

        var evidence = readEvidence(prepared, job.resultJson());
        if (evidence.status() == SOURCE_MISMATCH) {
            evidence = AssistantSalesQuestionEvidence.unavailable(SOURCE_MISMATCH, prepared.currency, Source.job(jobId));
        }
        return new AssistantSalesAnswerView(scope, status, null, evidence);
    }

    private AssistantSalesQuestionEvidence readEvidence(Prepared prepared, String resultJson) {
        long jobId = prepared.sourceSalesReportJobId;
        if (resultJson == null) {
            return AssistantSalesQuestionEvidence.unavailable(SOURCE_REPORT_UNVERIFIED, prepared.currency, Source.job(jobId));
        }
        return reports.findForJobResult(jobId, resultJson)
            .map(report -> snapshots.read(report, jobId, prepared.period, prepared.zone, prepared.currency))
            .orElseGet(() -> AssistantSalesQuestionEvidence.unavailable(SOURCE_REPORT_UNVERIFIED, prepared.currency, Source.job(jobId)));
    }

    private static void requireOwner(MemberPrincipal principal, Prepared prepared) {
        long memberId = requireReportRead(principal);
        if (prepared == null || prepared.memberId != memberId) {
            throw new AccessDeniedException("순매출 질문의 요청자가 아닙니다.");
        }
    }

    private static long requireReportRead(MemberPrincipal principal) {
        if (principal == null || principal.memberId() <= 0 || principal.role() == null
            || !AdminPermission.grantedTo(principal.role()).contains(AdminPermission.REPORT_READ)) {
            throw new AccessDeniedException("순매출 리포트 조회 권한이 없습니다.");
        }
        return principal.memberId();
    }

    private static boolean supported(LocalDate date) {
        return !date.isBefore(FIRST_DATE) && !date.isAfter(LAST_DATE);
    }

    public record Question(SalesReportPeriod.Type periodType, LocalDate date, CurrencyCode currency, long sourceSalesReportJobId, UUID requestKey) {

        public Question {
            if (periodType == null || (currency != CurrencyCode.KRW && currency != CurrencyCode.USD) || sourceSalesReportJobId <= 0
                || requestKey == null || (date != null && !supported(date))) {
                throw new IllegalArgumentException("순매출 질문 입력이 올바르지 않습니다.");
            }
        }
    }

    /** 검증된 요청자와 준비 시점의 기간을 묶는다. 사용할 때마다 현재 요청자의 권한을 다시 확인한다. */
    public static final class Prepared {

        private final long memberId;
        private final SalesReportPeriod period;
        private final ZoneId zone;
        private final CurrencyCode currency;
        private final long sourceSalesReportJobId;
        private final UUID requestKey;

        private Prepared(long memberId, SalesReportPeriod period, ZoneId zone, CurrencyCode currency, long sourceSalesReportJobId, UUID requestKey) {
            this.memberId = memberId;
            this.period = period;
            this.zone = zone;
            this.currency = currency;
            this.sourceSalesReportJobId = sourceSalesReportJobId;
            this.requestKey = requestKey;
        }

        public SalesReportPeriod period() {
            return period;
        }

        public ZoneId zone() {
            return zone;
        }
    }
}
