package com.commercefoundry.domainlayer.operationsassistant.application.service;

import com.commercefoundry.ai.masking.PiiMasker;
import com.commercefoundry.domainlayer.adminaudit.application.service.processor.OperationsAdminAuditProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobConcurrentRegistrationProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesInquiryResponse;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesInquirySubmitResponse;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter.AssistantSalesInquiryAdminPresenter;
import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantSalesInquirySubmitCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionErrorCode;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionException;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.RenderedAnswer;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Status;
import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantSalesInquiryAdminUseCase;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesInquiryAnswerProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesInquiryJobProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesInquiryStorageProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesInquiryStorageProcessor.Input;
import com.commercefoundry.global.properties.AssistantSalesInquiryProperties;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberPrincipal;
import java.text.Normalizer;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 어드민 매출 문장 문의를 작업으로 접수하고, 요청자 본인의 저장된 답을 읽는다. 질문 문장은 작업 입력에만 저장하고 로그 · 감사 · 응답에 싣지 않는다. */
@Service
@RequiredArgsConstructor
public class AssistantSalesInquiryFacade implements AssistantSalesInquiryAdminUseCase {

    static final int MAX_QUESTION_LENGTH = 200;
    static final String NOTICE_FAILED = "질문에 답하지 못했습니다. 잠시 후 새로 질문해 주세요.";
    private static final String JOB_TYPE = AssistantSalesInquiryJobProcessor.JOB_TYPE;
    private static final String DEDUP_PREFIX = "assistant-sales-inquiry:";
    private static final Pattern REQUEST_KEY = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    /** 건물번호와 헷갈리지 않게 단위가 붙은 수나 날짜만 본다. */
    private static final String COUNT_OR_DATE = "(?=\\d{1,4}\\s?(?:개|일|주|월|년|위|건|가지|종|분기)|\\d{4}-\\d{1,2}-\\d{1,2})";
    /**
     * "카테고리별로 3개월" 의 "별로 3" 은 마스커가 도로명 주소로 본다. 정해진 집계 단어 뒤에 있을 때만 "별 " 로 바꿔 접수를 살린다 —
     * 단어 앞에 다른 글자가 붙어 있으면 실제 도로명일 수 있어 그대로 두고 마스커 판정에 맡긴다.
     */
    private static final Pattern BREAKDOWN_ADVERB =
        Pattern.compile("(?<![\\p{L}\\p{N}])(상품|카테고리|채널|날짜|일|주|월|통화|결제수단)별로\\s?" + COUNT_OR_DATE);
    /**
     * "금액순으로 5개" · "달러로 11월" 의 "로 + 숫자" 도 같은 이유로 조사만 뺀다. 순위와 통화를 물을 때 흔히 쓰는 말만 정해 두고, 그 밖의 "…로 + 숫자" 는
     * 마스커 판정에 맡긴다.
     */
    private static final Pattern PARTICLE_BEFORE_NUMBER =
        Pattern.compile("(?<![\\p{L}\\p{N}])(?:((?:매출|금액|주문|판매|수량)?순|기준)으로|(순서)대로|(원화|달러)로)\\s?" + COUNT_OR_DATE);
    private static final PiiMasker MASKER = new PiiMasker(Map.of());

    private final AssistantSalesInquiryProperties properties;
    private final SalesReportProperties salesReportProperties;
    private final Clock clock;
    private final AssistantSalesInquiryJobProcessor handler;
    private final AssistantSalesInquiryAnswerProcessor answers;
    private final AssistantSalesInquiryStorageProcessor storage;
    private final JobConcurrentRegistrationProcessor registration;
    private final JobContextReadProcessor jobs;
    private final AssistantSalesInquiryAdminPresenter presenter;
    private final OperationsAdminAuditProcessor audit;

    /**
     * 접수. 순서는 권한 → 기능 플래그 → 이 인스턴스의 모델 유무 → 요청 키 → 문장 형식 → 개인정보 표현 → 작업 등록이다. 등록 전의 거절은 작업을 만들지 않는다.
     *
     * <p>감사({@code security-guide.md} §11-4): 요청 키(103) · 문장 형식(105) · 개인정보 표현(106)은 업무 미도달이라 남기지 않는다. 플래그 꺼짐 · 모델 없음 ·
     * 문장 충돌(409) · 작업 엔진 거절 · 저장소 실패는 FAILURE, 접수와 같은 문장 재요청은 문의 아이디로 SUCCESS 다.
     *
     * <p>트랜잭션을 여기 걸지 않는다 — 등록과 동시 등록에서 진 쪽의 다시 읽기는 {@link JobConcurrentRegistrationProcessor} 가 각자 트랜잭션을 연다.
     */
    @Override
    public AssistantSalesInquirySubmitResponse submit(MemberPrincipal principal, AssistantSalesInquirySubmitCommand command) {
        long memberId = requireReportRead(principal);
        if (!properties.enabled() || !handler.modelAvailable()) {
            audit.assistantSalesInquirySubmitted(memberId, null, false);
            throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.SUBMISSION_UNAVAILABLE);
        }
        String requestKey = parseRequestKey(command.requestKey());
        String question = parseQuestion(command.question());
        var zone = salesReportProperties.zone();
        var input = new Input(question, LocalDate.now(clock.withZone(zone)), zone);
        var request = new JobRequest(JOB_TYPE, storage.writeInput(input), DEDUP_PREFIX + memberId + ":" + requestKey, memberId, 0, null);
        Long inquiryId = null;
        try {
            // 작업 엔진 예외와 저장소 예외는 그대로 올린다 — 번역은 ExceptionHandler 가 한다
            var registered = registration.registerOrJoinActive(request);
            if (!registered.created()) {
                requireSameQuestion(request, question, registered.job());
            }
            inquiryId = registered.job().id();
            return presenter.toSubmitResponse(inquiryId, !registered.created());
        } finally {
            audit.assistantSalesInquirySubmitted(memberId, inquiryId, inquiryId != null);
        }
    }

    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public AssistantSalesInquiryResponse get(MemberPrincipal principal, String inquiryId) {
        long memberId = requireReportRead(principal);
        long id = parseInquiryId(inquiryId);
        var job = jobs.findById(id)
            .filter(row -> row.id() == id && JOB_TYPE.equals(row.type()) && Long.valueOf(memberId).equals(row.requestedByMemberId()))
            .orElseThrow(() -> new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.INQUIRY_NOT_FOUND));
        return presenter.toResponse(id, toView(job));
    }

    /** 접수한 날짜는 보지 않는다 — 자정을 넘긴 같은 키 · 같은 문장 재요청도 진행 중인 문의를 돌려받는다. */
    private void requireSameQuestion(JobRequest request, String question, Job active) {
        if (active.id() <= 0 || !request.type().equals(active.type()) || !request.dedupKey().equals(active.activeDedupKey())
            || !request.requestedByMemberId().equals(active.requestedByMemberId())) {
            throw new AccessDeniedException("매출 문의의 활성 작업을 조회할 수 없습니다.");
        }
        if (storage.readInput(active.payloadJson()).filter(input -> input.question().equals(question)).isEmpty()) {
            throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.REQUEST_CONFLICT);
        }
    }

    private AssistantSalesInquiryResultView toView(Job job) {
        Status status = switch (job.status()) {
            case QUEUED -> job.errorCode() == null ? Status.QUEUED : Status.RETRY_WAITING;
            case RUNNING -> Status.RUNNING;
            case FAILED -> Job.LEASE_EXPIRED.equals(job.errorCode()) ? Status.LEASE_EXPIRED : Status.FAILED;
            case CANCELLED -> Status.CANCELLED;
            case SUCCEEDED -> Status.SUCCEEDED;
        };
        String failureNotice = null;
        if (status == Status.FAILED) {
            String notice = handler.failureNotice(job.errorCode());
            failureNotice = notice == null ? NOTICE_FAILED : notice;
        }
        RenderedAnswer answer = status != Status.SUCCEEDED ? null : storage.readAnswer(job.resultJson())
            .map(stored -> new RenderedAnswer(stored, answers.text(stored), answers.notices(stored), job.finishedAt())).orElse(null);
        return new AssistantSalesInquiryResultView(status, status == Status.RETRY_WAITING ? job.scheduledAt() : null, failureNotice, answer);
    }

    private static String parseRequestKey(String requestKey) {
        if (requestKey == null || !REQUEST_KEY.matcher(requestKey).matches()) {
            throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.INVALID_REQUEST_KEY);
        }
        return requestKey.toLowerCase(Locale.ROOT);
    }

    /** 저장 · 대조 · 모델 전송에 쓰는 문장. 마스커가 바꾸는 문장은 가려서 보내지 않고 거절한다 — 가려진 문장은 다른 질문으로 해석될 수 있다. */
    private static String parseQuestion(String raw) {
        String question = raw == null ? "" : Normalizer.normalize(raw, Normalizer.Form.NFKC).strip();
        if (question.isEmpty() || question.codePointCount(0, question.length()) > MAX_QUESTION_LENGTH
            || question.codePoints().anyMatch(AssistantSalesInquiryFacade::isUnprintable)) {
            throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.INVALID_INQUIRY_TEXT);
        }
        // 공백을 여러 칸 넣은 주소도 마스커가 보게 한 칸으로 줄인다
        question = question.replaceAll("\\s+", " ");
        question = BREAKDOWN_ADVERB.matcher(question).replaceAll("$1별 ");
        question = PARTICLE_BEFORE_NUMBER.matcher(question).replaceAll("$1$2$3 ");
        if (!question.equals(MASKER.mask(question, List.of()))) {
            throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.PERSONAL_DATA_IN_INQUIRY);
        }
        return question;
    }

    /** 제어 · 서식 문자, 줄바꿈, 짝이 없는 서로게이트. */
    private static boolean isUnprintable(int codePoint) {
        return switch (Character.getType(codePoint)) {
            case Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SURROGATE -> true;
            default -> false;
        };
    }

    private static long parseInquiryId(String inquiryId) {
        try {
            long id = Long.parseLong(inquiryId);
            if (id > 0 && Long.toString(id).equals(inquiryId)) {
                return id;
            }
        } catch (NumberFormatException exception) {
            throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.INVALID_QUESTION_ID);
        }
        throw new AssistantSalesQuestionException(AssistantSalesQuestionErrorCode.INVALID_QUESTION_ID);
    }

    private static long requireReportRead(MemberPrincipal principal) {
        if (principal == null || principal.memberId() <= 0 || !AdminPermission.grantedTo(principal.role()).contains(AdminPermission.REPORT_READ)) {
            throw new AccessDeniedException("매출 문의 권한이 없습니다.");
        }
        return principal.memberId();
    }
}
