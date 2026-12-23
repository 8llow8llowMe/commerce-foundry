package com.commercefoundry.domainlayer.campaign.application.service.processor;

import com.commercefoundry.security.audit.AdminAuditLog;
import org.springframework.stereotype.Component;

@Component
public class CampaignAdminAuditProcessor {
    public void previewFinished(Long actorMemberId, boolean succeeded) {
        // 수신자 ID 목록이나 원격 응답은 감사 로그에도 남기지 않는다.
        AdminAuditLog.write("CAMPAIGN_RECIPIENT_PREVIEW", actorMemberId, AdminAuditLog.target("campaign-preview", "recipients"), succeeded);
    }

    /** @param campaignId 아이디를 받기 전에 실패했으면 null — 대상은 {@code -} 다 */
    public void campaignCreated(long actorMemberId, Long campaignId, boolean succeeded) {
        write("CAMPAIGN_CREATE", actorMemberId, campaignId, succeeded);
    }

    public void campaignUpdated(long actorMemberId, long campaignId, boolean succeeded) {
        write("CAMPAIGN_UPDATE", actorMemberId, campaignId, succeeded);
    }

    public void campaignActivated(long actorMemberId, long campaignId, boolean succeeded) {
        write("CAMPAIGN_ACTIVATE", actorMemberId, campaignId, succeeded);
    }

    public void campaignPaused(long actorMemberId, long campaignId, boolean succeeded) {
        write("CAMPAIGN_PAUSE", actorMemberId, campaignId, succeeded);
    }

    public void campaignEnded(long actorMemberId, long campaignId, boolean succeeded) {
        write("CAMPAIGN_END", actorMemberId, campaignId, succeeded);
    }

    /** 이름 · 제목 · 본문 · 시나리오 · 상태 값 · 실패 이유는 싣지 않는다 ({@code security-guide.md} §11-4). */
    private static void write(String action, long actorMemberId, Long campaignId, boolean succeeded) {
        AdminAuditLog.write(action, actorMemberId, campaignId == null ? null : AdminAuditLog.target("campaign", campaignId), succeeded);
    }
}
