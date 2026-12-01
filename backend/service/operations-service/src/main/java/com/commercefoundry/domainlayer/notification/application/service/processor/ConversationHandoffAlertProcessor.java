package com.commercefoundry.domainlayer.notification.application.service.processor;

import com.commercefoundry.domainlayer.notification.application.command.ConversationHandoffAlertCommand;
import com.commercefoundry.domainlayer.notification.application.port.out.CsHandoffAlertPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationBatchInsertPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 상담원 이관 알림 (#471-B2). 받는 사람 조회(원격)는 트랜잭션 밖, 판정 · 기록 · 알림 저장은 한 트랜잭션이다.
 *
 * <p>판정 순서(한 트랜잭션): 이미 받은 회차면 아무것도 하지 않는다 → 대화별 억제 판정(조건부 UPDATE) → 회차 기록 → 알렸으면 받는 사람마다 CS 이관 알림.
 * 제목 · 링크에는 고객 정보를 넣지 않는다.
 */
@Component
@RequiredArgsConstructor
public class ConversationHandoffAlertProcessor {
    static final String SOURCE_TYPE = "CS_HANDOFF";
    static final String TITLE = "상담원 연결을 기다리는 문의가 있습니다";
    static final int MAX_RECIPIENTS = 1000;

    private final NotificationRecipientPort recipients;
    private final CsHandoffAlertPort alerts;
    private final NotificationBatchInsertPort notifications;
    private final SnowflakeIdGenerator ids;

    /** 받는 사람(활성 운영자). 원격 호출이라 트랜잭션 밖에서 부른다. 실패는 그대로 던진다(컨슈머 재시도 → DLT). */
    public List<Long> recipients() {
        return recipients.findAllActiveAdminIds(AdminPermission.CS_READ);
    }

    /** @return 이번에 만든 알림(없으면 빈 목록 — 이미 받은 회차이거나 억제됨) */
    @Transactional
    public List<Notification> record(ConversationHandoffAlertCommand command, List<Long> recipientIds, Instant now, Duration window) {
        List<Long> targets = distinct(recipientIds);
        if (alerts.exists(command.handoffId())) {
            return List.of();
        }
        boolean notify = alerts.claim(command.conversationId(), now, window);
        alerts.record(command.handoffId(), command.conversationId(), notify, command.requestedAt());
        if (!notify) {
            return List.of();
        }
        String link = "/admin/support/conversations/" + command.conversationId();
        List<Notification> pending = new ArrayList<>(targets.size());
        for (long recipient : targets) {
            long id = ids.generateId();
            pending.add(Notification.create(id, new NotificationRequest(NotificationKind.CS_HANDOFF, NotificationSeverity.WARNING, TITLE, link, recipient,
                SOURCE_TYPE, id)));
        }
        return List.copyOf(notifications.insertAll(pending));
    }

    private static List<Long> distinct(List<Long> recipientIds) {
        if (recipientIds == null || recipientIds.isEmpty() || recipientIds.size() > MAX_RECIPIENTS) {
            throw new IllegalArgumentException("Invalid CS handoff alert recipients");
        }
        var distinct = new LinkedHashSet<Long>();
        for (Long recipient : recipientIds) {
            if (recipient == null || recipient <= 0) {
                throw new IllegalArgumentException("Invalid CS handoff alert recipients");
            }
            distinct.add(recipient);
        }
        return List.copyOf(distinct);
    }
}
