package com.commercefoundry.domainlayer.operationsassistant.application.service;

import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_JOB_MISSING;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_MISMATCH;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_REPORT_UNVERIFIED;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesQuestionResponse;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter.AssistantSalesQuestionAdminPresenter;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionErrorCode;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionException;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView.Scope;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView.SourceJobStatus;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Source;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionResultView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionResultView.Status;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesSubmissionView;
import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantSalesQuestionAdminUseCase;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesSnapshotProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 검증된 관리자 주체로 내부 순매출 질문을 준비하고, 확정 생성 작업에 연결된 저장 근거를 읽는다. */
@Service
@RequiredArgsConstructor
public class AssistantSalesQuestionFacade implements AssistantSalesQuestionAdminUseCase {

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
    private final AssistantSalesQuestionAdminPresenter presenter;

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
        return new Prepared(memberId, new EvidenceScope(period, zone, question.currency(), question.sourceSalesReportJobId()), question.requestKey());
    }

    /** 장래 작업 등록에 넘길 입력값을 만든다. 준비할 때 확정한 기간과 시간대를 유지한다. */
    public JobRequest toJobRequest(MemberPrincipal principal, Prepared prepared) {
        requireOwner(principal, prepared);
        var scope = prepared.scope;
        var payload = mapper.createObjectNode()
            .put("metric", "NET_SALES")
            .put("periodType", scope.period.type().name())
            .put("startDate", scope.period.startDate().toString())
            .put("endDate", scope.period.endDate().toString())
            .put("zone", scope.zone.getId())
            .put("currency", scope.currency.name())
            .put("sourceSalesReportJobId", Long.toString(scope.jobId));
        return new JobRequest(JOB_TYPE, mapper.writeValueAsString(payload), DEDUP_PREFIX + prepared.memberId + ":" + prepared.requestKey,
            prepared.memberId, 0, null);
    }

    /** 요청자 범위에서 이미 커밋된 활성 작업만 대조한다. 종료 뒤에는 활성 키가 해제된다. */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public AssistantSalesSubmissionView reviewSubmission(MemberPrincipal principal, Prepared prepared) {
        var request = toJobRequest(principal, prepared);
        var observed = registration.findActiveByDedupKey(request.type(), request.dedupKey());
        if (observed.isEmpty()) {
            return new AssistantSalesSubmissionView(AssistantSalesSubmissionView.Status.AWAITING_REGISTRATION_POLICY, null);
        }

        var active = observed.get();
        if (active.id() <= 0 || !request.type().equals(active.type()) || !request.dedupKey().equals(active.activeDedupKey())
            || !request.requestedByMemberId().equals(active.requestedByMemberId())) {
            throw new AccessDeniedException("순매출 질문의 활성 작업을 조회할 수 없습니다.");
        }
        if (!request.payloadJson().equals(active.payloadJson())) {
            return new AssistantSalesSubmissionView(AssistantSalesSubmissionView.Status.REQUEST_CONFLICT, null);
        }
        return new AssistantSalesSubmissionView(AssistantSalesSubmissionView.Status.SAME_ACTIVE_REQUEST, active.id());
    }

    /** 질문 행으로 현재 권한과 요청자를 확인하고, 확정된 질문의 저장 입력만 사용한다. */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Optional<AssistantSalesQuestionResultView> readResult(MemberPrincipal principal, long questionJobId) {
        return findResult(requireReportRead(principal), questionJobId);
    }

    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public AssistantSalesQuestionResponse get(MemberPrincipal principal, String questionId) {
        long memberId = requireReportRead(principal);
        long id = parseQuestionId(questionId);
        var view = findResult(memberId, id)
            .orElseThrow(() -> new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.NOT_FOUND));
        return presenter.toResponse(id, view);
    }

    private Optional<AssistantSalesQuestionResultView> findResult(long memberId, long questionJobId) {
        if (questionJobId <= 0) {
            return Optional.empty();
        }
        return jobs.findById(questionJobId)
            .filter(job -> job.id() == questionJobId && JOB_TYPE.equals(job.type()) && Long.valueOf(memberId).equals(job.requestedByMemberId()))
            .map(this::readQuestionResult);
    }

    private static long parseQuestionId(String questionId) {
        try {
            long id = Long.parseLong(questionId);
            if (id > 0 && Long.toString(id).equals(questionId)) {
                return id;
            }
        } catch (NumberFormatException exception) {
            throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.INVALID_QUESTION_ID);
        }
        throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.INVALID_QUESTION_ID);
    }

    private AssistantSalesQuestionResultView readQuestionResult(Job job) {
        Status status = switch (job.status()) {
            case QUEUED -> job.errorCode() == null ? Status.QUEUED : Status.RETRY_WAITING;
            case RUNNING -> Status.RUNNING;
            case FAILED -> Job.LEASE_EXPIRED.equals(job.errorCode()) ? Status.LEASE_EXPIRED : Status.FAILED;
            case CANCELLED -> Status.CANCELLED;
            case SUCCEEDED -> Status.SUCCEEDED;
        };
        Instant retryScheduledAt = status == Status.RETRY_WAITING ? job.scheduledAt() : null;
        var source = status == Status.SUCCEEDED ? readStoredScope(job.payloadJson(), job.finishedAt()).map(this::readSourceAnswer).orElse(null) : null;
        return new AssistantSalesQuestionResultView(status, retryScheduledAt, source);
    }

    /** 두 원천 Processor가 각자의 읽기 트랜잭션을 열고 확정 작업의 결과와 변경하지 않는 리포트를 제공한다. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AssistantSalesQuestionEvidence read(MemberPrincipal principal, Prepared prepared) {
        requireOwner(principal, prepared);
        var scope = prepared.scope;
        long jobId = scope.jobId;
        var result = jobs.findSucceededResult(jobId, SalesReportJobProcessor.TYPE);
        if (result.isEmpty()) {
            return AssistantSalesQuestionEvidence.unavailable(SOURCE_JOB_MISSING, scope.currency, Source.job(jobId));
        }
        return readEvidence(scope, result.get().resultJson());
    }

    /** 요청자의 질문 범위에서 원천 작업 상태와 성공한 저장 근거를 한 읽기 경계에서 관측한다. */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public AssistantSalesAnswerView readAnswer(MemberPrincipal principal, Prepared prepared) {
        requireOwner(principal, prepared);
        return readSourceAnswer(prepared.scope);
    }

    private AssistantSalesAnswerView readSourceAnswer(EvidenceScope input) {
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

    private AssistantSalesQuestionEvidence readEvidence(EvidenceScope input, String resultJson) {
        long jobId = input.jobId;
        if (resultJson == null) {
            return AssistantSalesQuestionEvidence.unavailable(SOURCE_REPORT_UNVERIFIED, input.currency, Source.job(jobId));
        }
        return reports.findForJobResult(jobId, resultJson)
            .map(report -> snapshots.read(report, jobId, input.period, input.zone, input.currency))
            .orElseGet(() -> AssistantSalesQuestionEvidence.unavailable(SOURCE_REPORT_UNVERIFIED, input.currency, Source.job(jobId)));
    }

    private Optional<EvidenceScope> readStoredScope(String payloadJson, Instant finishedAt) {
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
            if (!period.startDate().equals(start) || !period.endDate().equals(end) || !period.isFinishedBefore(LocalDate.ofInstant(finishedAt, zone))) {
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

    private record EvidenceScope(SalesReportPeriod period, ZoneId zone, CurrencyCode currency, long jobId) {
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
        private final EvidenceScope scope;
        private final UUID requestKey;

        private Prepared(long memberId, EvidenceScope scope, UUID requestKey) {
            this.memberId = memberId;
            this.scope = scope;
            this.requestKey = requestKey;
        }

        public SalesReportPeriod period() {
            return scope.period;
        }

        public ZoneId zone() {
            return scope.zone;
        }
    }
}
