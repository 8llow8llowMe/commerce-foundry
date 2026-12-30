package com.commercefoundry.domainlayer.adminaudit.application.service.processor;

import com.commercefoundry.domainlayer.adminaudit.application.model.OperationsAdminAuditAction;
import com.commercefoundry.security.audit.AdminAuditLog;
import java.time.LocalDate;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Protects synchronous profile/legal/footer/navigation HTTP audits, not deferred callbacks in an external transaction. */
@Component
public class OperationsAdminAuditProcessor {
    private final Logger diagnostic;

    public OperationsAdminAuditProcessor() {
        this(LoggerFactory.getLogger(OperationsAdminAuditProcessor.class));
    }

    OperationsAdminAuditProcessor(Logger diagnostic) {
        this.diagnostic = diagnostic;
    }

    public void profileSaved(Long actorMemberId, boolean succeeded) {
        write(OperationsAdminAuditAction.STORE_PROFILE_UPDATE, actorMemberId, "store-profile:1", succeeded);
    }

    public void legalDraftSaved(long actorMemberId, String type, String locale, boolean succeeded) {
        legalDocumentFinished(OperationsAdminAuditAction.LEGAL_DOCUMENT_DRAFT_SAVE, actorMemberId, type, locale, succeeded);
    }

    public void legalPublished(long actorMemberId, String type, String locale, boolean succeeded) {
        legalDocumentFinished(OperationsAdminAuditAction.LEGAL_DOCUMENT_PUBLISH, actorMemberId, type, locale, succeeded);
    }

    public void customerCareGuideDraftSaved(long actorMemberId, String locale, boolean succeeded) {
        write(OperationsAdminAuditAction.CUSTOMER_CARE_GUIDE_DRAFT_SAVE, actorMemberId, customerCareGuideTarget(locale), succeeded);
    }

    public void customerCareGuidePublished(long actorMemberId, String locale, boolean succeeded) {
        write(OperationsAdminAuditAction.CUSTOMER_CARE_GUIDE_PUBLISH, actorMemberId, customerCareGuideTarget(locale), succeeded);
    }

    public void footerDraftSaved(long actorMemberId, boolean succeeded) {
        write(OperationsAdminAuditAction.STORE_FOOTER_DRAFT_SAVE, actorMemberId, "store-footer:1", succeeded);
    }

    public void footerPublished(long actorMemberId, boolean succeeded) {
        write(OperationsAdminAuditAction.STORE_FOOTER_PUBLISH, actorMemberId, "store-footer:1", succeeded);
    }

    public void navigationDraftSaved(long actorMemberId, boolean succeeded) {
        write(OperationsAdminAuditAction.STORE_NAVIGATION_DRAFT_SAVE, actorMemberId, "store-navigation:1", succeeded);
    }

    public void navigationPublished(long actorMemberId, boolean succeeded) {
        write(OperationsAdminAuditAction.STORE_NAVIGATION_PUBLISH, actorMemberId, "store-navigation:1", succeeded);
    }

    public void themeDraftSaved(long actorMemberId, boolean succeeded) {
        write(OperationsAdminAuditAction.STORE_THEME_DRAFT_SAVE, actorMemberId, "store-theme:1", succeeded);
    }

    public void themePublished(long actorMemberId, boolean succeeded) {
        write(OperationsAdminAuditAction.STORE_THEME_PUBLISH, actorMemberId, "store-theme:1", succeeded);
    }

    public void themeDraftRestored(long actorMemberId, boolean succeeded) {
        write(OperationsAdminAuditAction.STORE_THEME_DRAFT_RESTORE, actorMemberId, "store-theme:1", succeeded);
    }

    public void brandDraftSaved(long actorMemberId, boolean succeeded) {
        write(OperationsAdminAuditAction.STORE_BRAND_DRAFT_SAVE, actorMemberId, "store-brand:1", succeeded);
    }

    public void brandPublished(long actorMemberId, boolean succeeded) {
        write(OperationsAdminAuditAction.STORE_BRAND_PUBLISH, actorMemberId, "store-brand:1", succeeded);
    }

    public void brandUploaded(long actorMemberId, boolean succeeded) {
        write(OperationsAdminAuditAction.STORE_BRAND_UPLOAD, actorMemberId, "store-brand:1", succeeded);
    }

    /** 법률 문서 AI 초안 생성. 행위 · 행위자 · 작업 식별자 · 성공 여부만 남기고 요청 · 본문은 남기지 않는다. 작업 식별자를 모르면 대상은 비운다. */
    public void legalDraftGenerationRegistered(long actorMemberId, Long jobId, boolean succeeded) {
        write(OperationsAdminAuditAction.LEGAL_DRAFT_GENERATION_REGISTER, actorMemberId, legalDraftGenerationTarget(jobId), succeeded);
    }

    public void legalDraftGenerationReviewed(long actorMemberId, long jobId, boolean succeeded) {
        write(OperationsAdminAuditAction.LEGAL_DRAFT_GENERATION_REVIEW, actorMemberId, legalDraftGenerationTarget(jobId), succeeded);
    }

    public void legalDraftGenerationCancelled(long actorMemberId, long jobId, boolean succeeded) {
        write(OperationsAdminAuditAction.LEGAL_DRAFT_GENERATION_CANCEL, actorMemberId, legalDraftGenerationTarget(jobId), succeeded);
    }

    /**
     * 정산 재대사 등록(#219 PR3c). 행위 · 행위자 · 요청 기간 · 성공 여부만 남긴다 — 기간은 ISO 날짜라 {@code settlement-reconcile?from=&to=} 형식에 맞고
     * 금액 · 결제키 · 주문번호는 애초에 없다. 날짜를 모르면 대상은 비운다.
     */
    public void settlementReconcileRequested(long actorMemberId, LocalDate from, LocalDate to, boolean succeeded) {
        String target = from == null || to == null ? null : "settlement-reconcile?from=" + from + "&to=" + to;
        write(OperationsAdminAuditAction.SETTLEMENT_RECONCILE_REQUEST, actorMemberId, target, succeeded);
    }

    /**
     * 운영 비서 순매출 질문 접수(#224). 행위 · 행위자 · 질문 작업 식별자 · 성공 여부만 남긴다 — 기간 · 통화 · 요청 키 · 근거 리포트는 남기지 않는다.
     * 같은 키의 진행 중 질문을 돌려준 재요청도 그 질문 식별자로 남는다. 식별자를 모르면(거절 · 실패) 대상은 비운다.
     */
    public void assistantQuestionSubmitted(long actorMemberId, Long questionId, boolean succeeded) {
        write(OperationsAdminAuditAction.ASSISTANT_QUESTION_SUBMIT, actorMemberId,
            questionId == null ? null : AdminAuditLog.target("assistant-question", questionId), succeeded);
    }

    /**
     * 운영 비서 매출 문장 문의 접수(#224). 행위 · 행위자 · 문의 작업 식별자 · 성공 여부만 남긴다 — 질문 문장과 요청 키는 남기지 않는다.
     * 같은 키의 진행 중 문의를 돌려준 재요청도 그 식별자로 남는다. 식별자를 모르면(거절 · 실패) 대상은 비운다.
     */
    public void assistantSalesInquirySubmitted(long actorMemberId, Long inquiryId, boolean succeeded) {
        write(OperationsAdminAuditAction.ASSISTANT_SALES_INQUIRY_SUBMIT, actorMemberId,
            inquiryId == null ? null : AdminAuditLog.target("assistant-sales-inquiry", inquiryId), succeeded);
    }

    /**
     * 운영 비서 탐지 결과 설명 접수(#224). 행위 · 행위자 · 설명 작업 식별자 · 성공 여부만 남긴다 — 탐지 종류와 요청 키는 남기지 않는다.
     * 같은 키의 진행 중 설명을 돌려준 재요청도 그 식별자로 남는다. 식별자를 모르면(거절 · 실패) 대상은 비운다.
     */
    public void assistantFindingExplanationRequested(long actorMemberId, Long explanationId, boolean succeeded) {
        write(OperationsAdminAuditAction.ASSISTANT_FINDING_EXPLANATION_REQUEST, actorMemberId,
            explanationId == null ? null : AdminAuditLog.target("assistant-finding-explanation", explanationId), succeeded);
    }

    private static String legalDraftGenerationTarget(Long jobId) {
        return jobId == null ? null : AdminAuditLog.target("legal-draft-generation", jobId);
    }

    private static String customerCareGuideTarget(String locale) {
        return "ko".equals(locale) || "en".equals(locale) ? AdminAuditLog.target("customer-care-guide", locale) : "-";
    }

    private void legalDocumentFinished(OperationsAdminAuditAction action, long actorMemberId, String type, String locale, boolean succeeded) {
        // Only fixed codes may reach audit metadata; never pass path input or document text.
        String target = ("TERMS".equals(type) || "PRIVACY".equals(type)) && ("ko".equals(locale) || "en".equals(locale))
            ? AdminAuditLog.target("legal-document", type.toLowerCase(Locale.ROOT) + "-" + locale) : "-";
        write(action, actorMemberId, target, succeeded);
    }

    private void write(OperationsAdminAuditAction action, Long actorMemberId, String target, boolean succeeded) {
        try {
            AdminAuditLog.write(action.name(), actorMemberId, target, succeeded);
        } catch (RuntimeException exception) {
            try {
                // Diagnose type/action/actor only; never message, cause, stack, target or body.
                diagnostic.warn("Admin audit unavailable action={} actorMemberId={} exceptionType={}",
                    action.name(), actorMemberId, exception.getClass().getName());
            } catch (RuntimeException ignored) {
                // A diagnostic failure must not change the completed business result or original exception.
            }
        }
    }
}
