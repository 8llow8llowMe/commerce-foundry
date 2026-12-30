package com.commercefoundry.domainlayer.operationsassistant.application.service;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.OperationsAdminAuditProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobConcurrentRegistrationProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantFindingExplanationResponse;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantFindingExplanationSubmitResponse;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter.AssistantFindingExplanationAdminPresenter;
import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantFindingExplanationSubmitCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantFindingErrorCode;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantFindingException;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.Explanation;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.Status;
import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantFindingExplanationAdminUseCase;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingExplanationFactProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingExplanationJobProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingExplanationStorageProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingQueryProcessor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.global.properties.AssistantFindingExplanationProperties;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberPrincipal;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 어드민 탐지 결과 설명을 작업으로 접수하고, 요청자 본인의 저장된 설명을 읽는다. 어떤 종류를 다룰 수 있는지는 탐지 결과 목록과 같은 판정
 * ({@link AssistantFindingQueryProcessor#visibleOpenType})이고, 접수할 때와 읽을 때 모두 본다.
 */
@Service
@RequiredArgsConstructor
public class AssistantFindingExplanationFacade implements AssistantFindingExplanationAdminUseCase {

    static final String NOTICE_FAILED = "설명을 만들지 못했습니다. 잠시 후 다시 요청해 주세요.";
    private static final String JOB_TYPE = AssistantFindingExplanationJobProcessor.JOB_TYPE;
    private static final String DEDUP_PREFIX = "assistant-finding-explanation:";
    private static final Pattern REQUEST_KEY = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern TYPE_NAME = Pattern.compile("[A-Z][A-Z0-9_]{0,47}");

    private final AssistantFindingExplanationProperties properties;
    private final AssistantFindingExplanationJobProcessor handler;
    private final AssistantFindingExplanationFactProcessor facts;
    private final AssistantFindingExplanationStorageProcessor storage;
    private final AssistantFindingQueryProcessor findings;
    private final JobConcurrentRegistrationProcessor registration;
    private final JobContextReadProcessor jobs;
    private final AssistantFindingExplanationAdminPresenter presenter;
    private final OperationsAdminAuditProcessor audit;

    /**
     * 접수. 순서는 권한 → 기능 플래그 → 이 인스턴스의 모델 유무 → 요청 키 → 종류 형식 → 볼 수 있는 종류 → 작업 등록이다. 등록 전의 거절은 작업을 만들지 않는다.
     *
     * <p>감사({@code security-guide.md} §11-4): 요청 키(104) · 종류 형식(103)은 업무 미도달이라 남기지 않는다. 플래그 꺼짐 · 모델 없음 · 볼 수 없는 종류(404) ·
     * 종류 충돌(409) · 작업 엔진 거절 · 저장소 실패는 FAILURE, 접수와 같은 종류 재요청은 설명 아이디로 SUCCESS 다.
     *
     * <p>트랜잭션을 여기 걸지 않는다 — 등록과 동시 등록에서 진 쪽의 다시 읽기는 {@link JobConcurrentRegistrationProcessor} 가 각자 트랜잭션을 연다.
     */
    @Override
    public AssistantFindingExplanationSubmitResponse submit(MemberPrincipal principal, AssistantFindingExplanationSubmitCommand command) {
        var permissions = requireReportRead(principal);
        long memberId = principal.memberId();
        if (!properties.enabled() || !handler.modelAvailable()) {
            audit.assistantFindingExplanationRequested(memberId, null, false);
            throw new AssistantFindingException(AssistantFindingErrorCode.EXPLANATION_UNAVAILABLE);
        }
        String requestKey = parseRequestKey(command.requestKey());
        String typeName = parseTypeName(command.type());
        Long explanationId = null;
        try {
            var type = findings.visibleOpenType(typeName, permissions)
                .orElseThrow(() -> new AssistantFindingException(AssistantFindingErrorCode.EXPLANATION_TYPE_NOT_FOUND));
            var request = new JobRequest(JOB_TYPE, storage.writeInput(type), DEDUP_PREFIX + memberId + ":" + requestKey, memberId, 0, null);
            // 작업 엔진 예외와 저장소 예외는 그대로 올린다 — 번역은 ExceptionHandler 가 한다
            var registered = registration.registerOrJoinActive(request);
            if (!registered.created()) {
                requireSameType(request, type, registered.job());
            }
            explanationId = registered.job().id();
            return presenter.toSubmitResponse(explanationId, !registered.created(), type);
        } finally {
            audit.assistantFindingExplanationRequested(memberId, explanationId, explanationId != null);
        }
    }

    /** 접수한 뒤 역할이 바뀌었거나 탐지가 꺼졌으면, 본인이 접수한 설명이라도 없는 것과 같다. */
    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public AssistantFindingExplanationResponse get(MemberPrincipal principal, String explanationId) {
        var permissions = requireReportRead(principal);
        long id = parseExplanationId(explanationId);
        var job = jobs.findById(id)
            .filter(row -> row.id() == id && JOB_TYPE.equals(row.type()) && Long.valueOf(principal.memberId()).equals(row.requestedByMemberId()))
            .orElseThrow(() -> new AssistantFindingException(AssistantFindingErrorCode.EXPLANATION_NOT_FOUND));
        var type = storage.readInput(job.payloadJson()).flatMap(requested -> findings.visibleOpenType(requested.name(), permissions))
            .orElseThrow(() -> new AssistantFindingException(AssistantFindingErrorCode.EXPLANATION_NOT_FOUND));
        return presenter.toResponse(id, toView(job, type));
    }

    private void requireSameType(JobRequest request, AssistantFindingType type, Job active) {
        if (active.id() <= 0 || !request.type().equals(active.type()) || !request.dedupKey().equals(active.activeDedupKey())
            || !request.requestedByMemberId().equals(active.requestedByMemberId())) {
            throw new AccessDeniedException("탐지 결과 설명의 활성 작업을 조회할 수 없습니다.");
        }
        if (storage.readInput(active.payloadJson()).filter(type::equals).isEmpty()) {
            throw new AssistantFindingException(AssistantFindingErrorCode.EXPLANATION_REQUEST_CONFLICT);
        }
    }

    private AssistantFindingExplanationResultView toView(Job job, AssistantFindingType type) {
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
        Explanation explanation = status != Status.SUCCEEDED ? null
            : storage.readExplanation(job.resultJson()).filter(stored -> stored.type() == type).orElse(null);
        return new AssistantFindingExplanationResultView(type, status, status == Status.RETRY_WAITING ? job.scheduledAt() : null, failureNotice,
            explanation, explanation == null ? List.of() : facts.notices(explanation.snapshot()));
    }

    private static String parseRequestKey(String requestKey) {
        if (requestKey == null || !REQUEST_KEY.matcher(requestKey).matches()) {
            throw new AssistantFindingException(AssistantFindingErrorCode.INVALID_REQUEST_KEY);
        }
        return requestKey.toLowerCase(Locale.ROOT);
    }

    private static String parseTypeName(String type) {
        if (type == null || !TYPE_NAME.matcher(type).matches()) {
            throw new AssistantFindingException(AssistantFindingErrorCode.INVALID_EXPLANATION_TYPE);
        }
        return type;
    }

    private static long parseExplanationId(String explanationId) {
        try {
            long id = Long.parseLong(explanationId);
            if (id > 0 && Long.toString(id).equals(explanationId)) {
                return id;
            }
        } catch (NumberFormatException exception) {
            throw new AssistantFindingException(AssistantFindingErrorCode.INVALID_EXPLANATION_ID);
        }
        throw new AssistantFindingException(AssistantFindingErrorCode.INVALID_EXPLANATION_ID);
    }

    private static Set<AdminPermission> requireReportRead(MemberPrincipal principal) {
        if (principal == null || principal.memberId() <= 0) {
            throw new AccessDeniedException("탐지 결과 설명 권한이 없습니다.");
        }
        var permissions = AdminPermission.grantedTo(principal.role());
        if (!permissions.contains(AdminPermission.REPORT_READ)) {
            throw new AccessDeniedException("탐지 결과 설명 권한이 없습니다.");
        }
        return permissions;
    }
}
