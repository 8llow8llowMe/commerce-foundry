package com.commercefoundry.domainlayer.operationsassistant.application.service;

import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_JOB_MISSING;
import static com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionSourceFacade.supported;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.OperationsAdminAuditProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobConcurrentRegistrationProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRegistration;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesQuestionResponse;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesQuestionSubmitResponse;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter.AssistantSalesQuestionAdminPresenter;
import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantSalesQuestionSubmitCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionErrorCode;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionException;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Source;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionResultView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionResultView.Status;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionSubmissionInfo;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesSubmissionView;
import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantSalesQuestionAdminUseCase;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionSourceFacade.EvidenceScope;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.OperationsAssistantProperties;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** 검증된 관리자 주체로 순매출 질문을 준비 · 접수하고, 확정 생성 작업에 연결된 저장 근거를 읽는다. */
@Service
@RequiredArgsConstructor
public class AssistantSalesQuestionFacade implements AssistantSalesQuestionAdminUseCase {

    public static final String JOB_TYPE = JobRequesterAccess.ASSISTANT_SALES_QUESTION;
    private static final String DEDUP_PREFIX = "assistant-sales-question:";
    private static final Pattern REQUEST_KEY = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern ISO_DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    private static final Pattern POSITIVE_ID = Pattern.compile("[1-9][0-9]{0,18}");
    private static final Set<String> QUESTION_PERIOD_TYPES = Set.of("DAILY", "WEEKLY", "MONTHLY");

    private final SalesReportProperties properties;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final JobContextReadProcessor jobs;
    private final JobRegistrationProcessor registration;
    private final AssistantSalesQuestionSourceFacade sourceReads;
    private final AssistantSalesQuestionAdminPresenter presenter;
    private final JobConcurrentRegistrationProcessor concurrentRegistration;
    private final OperationsAssistantProperties assistantProperties;
    private final OperationsAdminAuditProcessor audit;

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
        if (!supported(period.startDate()) || !supported(period.endDate())) {
            throw new IllegalArgumentException("매장 시간대에서 끝난 기간만 지정할 수 있습니다.");
        }
        if (!period.isFinishedBefore(today)) {
            throw new UnfinishedPeriodException();
        }
        return new Prepared(memberId, new EvidenceScope(period, zone, question.currency(), question.sourceSalesReportJobId()), question.requestKey());
    }

    /** 장래 작업 등록에 넘길 입력값을 만든다. 준비할 때 확정한 기간과 시간대를 유지한다. */
    public JobRequest toJobRequest(MemberPrincipal principal, Prepared prepared) {
        requireOwner(principal, prepared);
        var scope = prepared.scope;
        var payload = mapper.createObjectNode()
            .put("metric", "NET_SALES")
            .put("periodType", scope.period().type().name())
            .put("startDate", scope.period().startDate().toString())
            .put("endDate", scope.period().endDate().toString())
            .put("zone", scope.zone().getId())
            .put("currency", scope.currency().name())
            .put("sourceSalesReportJobId", Long.toString(scope.jobId()));
        return new JobRequest(JOB_TYPE, mapper.writeValueAsString(payload), DEDUP_PREFIX + prepared.memberId + ":" + prepared.requestKey,
            prepared.memberId, 0, null);
    }

    /** 요청자 범위에서 이미 커밋된 활성 작업만 대조한다. 종료 뒤에는 활성 키가 해제된다. */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public AssistantSalesSubmissionView reviewSubmission(MemberPrincipal principal, Prepared prepared) {
        var request = toJobRequest(principal, prepared);
        var observed = registration.findActiveByDedupKey(request.type(), request.dedupKey());
        return observed.map(active -> compareActiveSubmission(request, active))
            .orElseGet(() -> new AssistantSalesSubmissionView(AssistantSalesSubmissionView.Status.AWAITING_REGISTRATION_POLICY, null));
    }

    /** 처리기가 등록된 환경에서만 기존 Job 등록과 활성 요청 키를 사용해 내부 접수를 확정한다. */
    @Transactional
    public AssistantSalesSubmissionView submitPrepared(MemberPrincipal principal, Prepared prepared) {
        return register(principal, prepared);
    }

    /**
     * 어드민 질문 접수. 순서는 권한 → 기능 플래그 → 요청 키 · 입력 형식 → 기간 준비 → 기존 Job 등록이다. 등록 전 단계의 거절은 작업 · outbox 를 쓰지 않는다.
     *
     * <p>감사({@code security-guide.md} §11-4): 요청 키(103) · 본문 형식(102)은 업무 미도달이라 남기지 않는다. 플래그 꺼짐 · 끝나지 않은 기간(104) ·
     * 입력 충돌(409) · 작업 엔진 거절 · 저장소 실패는 FAILURE, 접수와 같은 질문 재요청은 질문 ID 로 SUCCESS 다.
     *
     * <p>트랜잭션을 여기 걸지 않는다 — 등록 · 동시 등록 패자의 다시 읽기는 {@link JobConcurrentRegistrationProcessor} 아래 Processor 가 각자 트랜잭션을 연다
     * (유니크 키에서 진 트랜잭션은 중단돼 같은 트랜잭션에서 다시 읽을 수 없다). 검증 동안 커넥션을 잡지 않고, 감사 줄은 등록 결과가 확정된 뒤 바로 남는다.
     */
    @Override
    public AssistantSalesQuestionSubmitResponse submit(MemberPrincipal principal, AssistantSalesQuestionSubmitCommand command) {
        long memberId = requireReportRead(principal);
        if (!assistantProperties.questionSubmissionEnabled()) {
            throw auditedFailure(memberId, AssistantSalesQuestionErrorCode.SUBMISSION_UNAVAILABLE);
        }
        Question question = parseQuestion(command);
        Prepared prepared;
        try {
            prepared = prepare(principal, question);
        } catch (UnfinishedPeriodException exception) {
            throw auditedFailure(memberId, AssistantSalesQuestionErrorCode.UNFINISHED_PERIOD);
        } catch (IllegalArgumentException exception) {
            // 지원 범위 밖 날짜 — 본문 형식 오류와 같다. 예외 원문을 응답에 싣지 않는다
            throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.INVALID_QUESTION_INPUT, exception);
        }
        Long questionId = null;
        try {
            // 작업 엔진 예외(처리기 미등록 · 끝난 승자와의 충돌 등)와 저장소 예외는 그대로 올린다 — 컨텍스트 간 규칙상 예외 번역은 ExceptionHandler 가 한다
            AssistantSalesSubmissionView view = registerOrJoinActive(principal, prepared);
            boolean replayed = switch (view.status()) {
                case ACCEPTED -> false;
                case SAME_ACTIVE_REQUEST -> true;
                case REQUEST_CONFLICT -> throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.REQUEST_CONFLICT);
                case AWAITING_REGISTRATION_POLICY -> throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.SUBMISSION_UNAVAILABLE);
            };
            questionId = view.activeJobId();
            var scope = prepared.scope;
            var period = scope.period();
            return presenter.toSubmitResponse(new AssistantSalesQuestionSubmissionInfo(questionId, replayed, period.type().name(), period.startDate(),
                period.endDate(), scope.zone(), scope.currency()));
        } finally {
            audit.assistantQuestionSubmitted(memberId, questionId, questionId != null);
        }
    }

    private AssistantSalesQuestionException auditedFailure(long memberId, AssistantSalesQuestionErrorCode error) {
        audit.assistantQuestionSubmitted(memberId, null, false);
        return new AssistantSalesQuestionException(error);
    }

    /** 요청 키 · 본문 형식만 본다. 기간이 끝났는지는 {@link #prepare} 가 매장 시간대로 판정한다. */
    private static Question parseQuestion(AssistantSalesQuestionSubmitCommand command) {
        UUID requestKey = parseRequestKey(command == null ? null : command.requestKey());
        if (command == null) {
            throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.INVALID_QUESTION_INPUT);
        }
        try {
            return new Question(parsePeriodType(command.periodType()), parseDate(command.date()), parseCurrency(command.currency()),
                parseSourceJobId(command.sourceSalesReportJobId()), requestKey);
        } catch (IllegalArgumentException exception) {
            // 예외 원문을 응답에 싣지 않는다
            throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.INVALID_QUESTION_INPUT, exception);
        }
    }

    private static UUID parseRequestKey(String requestKey) {
        if (requestKey == null || !REQUEST_KEY.matcher(requestKey).matches()) {
            throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.INVALID_REQUEST_KEY);
        }
        return UUID.fromString(requestKey.toLowerCase(Locale.ROOT));
    }

    /** 매출 리포트에 기간 단위가 늘어도 질문은 이 목록(Presenter {@code PeriodUnit} 와 같은 집합)만 받는다. */
    private static SalesReportPeriod.Type parsePeriodType(String periodType) {
        if (periodType == null || !QUESTION_PERIOD_TYPES.contains(periodType)) {
            throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.INVALID_QUESTION_INPUT);
        }
        return SalesReportPeriod.Type.valueOf(periodType);
    }

    private static LocalDate parseDate(String date) {
        if (date == null) {
            return null;
        }
        if (!ISO_DATE.matcher(date).matches()) {
            throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.INVALID_QUESTION_INPUT);
        }
        try {
            return LocalDate.parse(date);
        } catch (DateTimeParseException exception) {
            throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.INVALID_QUESTION_INPUT, exception);
        }
    }

    private static CurrencyCode parseCurrency(String currency) {
        if (CurrencyCode.KRW.name().equals(currency)) {
            return CurrencyCode.KRW;
        }
        if (CurrencyCode.USD.name().equals(currency)) {
            return CurrencyCode.USD;
        }
        throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.INVALID_QUESTION_INPUT);
    }

    private static long parseSourceJobId(String sourceJobId) {
        if (sourceJobId == null || !POSITIVE_ID.matcher(sourceJobId).matches()) {
            throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.INVALID_QUESTION_INPUT);
        }
        try {
            return Long.parseLong(sourceJobId);
        } catch (NumberFormatException exception) {
            throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.INVALID_QUESTION_INPUT, exception);
        }
    }

    private AssistantSalesSubmissionView register(MemberPrincipal principal, Prepared prepared) {
        var request = toJobRequest(principal, prepared);
        return toSubmissionView(request, registration.register(request));
    }

    /** 어드민 접수 — 같은 키 동시 등록에서 진 요청은 이긴 활성 작업을 다시 읽어 같은 입력이면 그 ID, 다르면 충돌로 답한다. */
    private AssistantSalesSubmissionView registerOrJoinActive(MemberPrincipal principal, Prepared prepared) {
        var request = toJobRequest(principal, prepared);
        return toSubmissionView(request, concurrentRegistration.registerOrJoinActive(request));
    }

    private static AssistantSalesSubmissionView toSubmissionView(JobRequest request, JobRegistration result) {
        if (result.created()) {
            return new AssistantSalesSubmissionView(AssistantSalesSubmissionView.Status.ACCEPTED, result.job().id());
        }
        return compareActiveSubmission(request, result.job());
    }

    private static AssistantSalesSubmissionView compareActiveSubmission(JobRequest request, Job active) {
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
        var source = status == Status.SUCCEEDED ? sourceReads.readStoredScope(job.payloadJson(), job.finishedAt()).map(sourceReads::readSourceAnswer).orElse(null) : null;
        return new AssistantSalesQuestionResultView(status, retryScheduledAt, source);
    }

    /** 두 원천 Processor가 각자의 읽기 트랜잭션을 열고 확정 작업의 결과와 변경하지 않는 리포트를 제공한다. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AssistantSalesQuestionEvidence read(MemberPrincipal principal, Prepared prepared) {
        requireOwner(principal, prepared);
        var scope = prepared.scope;
        long jobId = scope.jobId();
        var result = jobs.findSucceededResult(jobId, SalesReportJobProcessor.TYPE);
        if (result.isEmpty()) {
            return AssistantSalesQuestionEvidence.unavailable(SOURCE_JOB_MISSING, scope.currency(), Source.job(jobId));
        }
        return sourceReads.readEvidence(scope, result.get().resultJson());
    }

    /** 요청자의 질문 범위에서 원천 작업 상태와 성공한 저장 근거를 한 읽기 경계에서 관측한다. */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public AssistantSalesAnswerView readAnswer(MemberPrincipal principal, Prepared prepared) {
        requireOwner(principal, prepared);
        return sourceReads.readSourceAnswer(prepared.scope);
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

    public record Question(SalesReportPeriod.Type periodType, LocalDate date, CurrencyCode currency, long sourceSalesReportJobId, UUID requestKey) {

        public Question {
            if (periodType == null || (currency != CurrencyCode.KRW && currency != CurrencyCode.USD) || sourceSalesReportJobId <= 0
                || requestKey == null || (date != null && !supported(date))) {
                throw new IllegalArgumentException("순매출 질문 입력이 올바르지 않습니다.");
            }
        }
    }

    /**
     * 지원 범위 안이지만 매장 시간대에서 아직 끝나지 않은 기간. 기존 호출자를 위해 {@link IllegalArgumentException} 과 같은 문구를 유지한다.
     * 이 패키지 밖에서는 구분하지 않는다 — 공개 {@link #prepare} 를 부르는 내부 호출자는 지금처럼 {@link IllegalArgumentException} 으로만 받는다.
     */
    static final class UnfinishedPeriodException extends IllegalArgumentException {

        private UnfinishedPeriodException() {
            super("매장 시간대에서 끝난 기간만 지정할 수 있습니다.");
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
            return scope.period();
        }

        public ZoneId zone() {
            return scope.zone();
        }
    }
}
