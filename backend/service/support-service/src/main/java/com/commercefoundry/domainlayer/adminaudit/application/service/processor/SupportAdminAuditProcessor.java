package com.commercefoundry.domainlayer.adminaudit.application.service.processor;

import com.commercefoundry.domainlayer.adminaudit.application.model.SupportAdminAuditAction;
import com.commercefoundry.security.audit.AdminAuditLog;
import org.springframework.stereotype.Component;

/** 값·원문·예외 메시지는 기록하지 않는다. AdminAuditLog는 트랜잭션 완료 결과도 반영한다. */
@Component
public class SupportAdminAuditProcessor {

    public void created(long actor, Long documentId, boolean succeeded) {
        write(SupportAdminAuditAction.KNOWLEDGE_CREATE, actor, documentId, succeeded);
    }

    public void edited(long actor, long documentId, boolean succeeded) {
        write(SupportAdminAuditAction.KNOWLEDGE_EDIT, actor, documentId, succeeded);
    }

    public void draftCreated(long actor, long documentId, boolean succeeded) {
        write(SupportAdminAuditAction.KNOWLEDGE_DRAFT_CREATE, actor, documentId, succeeded);
    }

    public void approved(long actor, long documentId, boolean succeeded) {
        write(SupportAdminAuditAction.KNOWLEDGE_APPROVE, actor, documentId, succeeded);
    }

    public void published(long actor, long documentId, boolean succeeded) {
        write(SupportAdminAuditAction.KNOWLEDGE_PUBLISH, actor, documentId, succeeded);
    }

    public void archived(long actor, long documentId, boolean succeeded) {
        write(SupportAdminAuditAction.KNOWLEDGE_ARCHIVE, actor, documentId, succeeded);
    }

    private void write(SupportAdminAuditAction action, long actor, Long documentId, boolean succeeded) {
        AdminAuditLog.write(action.name(), actor, documentId == null ? null : AdminAuditLog.target(action.getTargetType(), documentId), succeeded);
    }

    public void assigned(long actor, long conversationId, boolean succeeded) {
        write(SupportAdminAuditAction.CONVERSATION_ASSIGN, actor, conversationId, succeeded);
    }

    public void statusChanged(long actor, long conversationId, boolean succeeded) {
        write(SupportAdminAuditAction.CONVERSATION_STATUS_CHANGE, actor, conversationId, succeeded);
    }

    /** 본문은 남기지 않는다. 같은 키 재생도 한 줄이다. */
    public void messageSent(long actor, long conversationId, boolean succeeded) {
        write(SupportAdminAuditAction.CONVERSATION_MESSAGE_SEND, actor, conversationId, succeeded);
    }

    public void retentionHoldPlaced(long actor, long conversationId, boolean succeeded) {
        write(SupportAdminAuditAction.CONVERSATION_RETENTION_HOLD_PLACE, actor, conversationId, succeeded);
    }

    public void retentionHoldReleased(long actor, long conversationId, boolean succeeded) {
        write(SupportAdminAuditAction.CONVERSATION_RETENTION_HOLD_RELEASE, actor, conversationId, succeeded);
    }

    /** 사유 · 메모(자유 입력)는 남기지 않는다. 같은 내용의 재등록(200 재생)도 성공 한 줄이다. */
    public void messageFeedbackCreated(long actor, long conversationId, boolean succeeded) {
        write(SupportAdminAuditAction.CS_MESSAGE_FEEDBACK_CREATE, actor, conversationId, succeeded);
    }
}
